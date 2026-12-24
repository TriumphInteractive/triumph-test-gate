package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Records a baseline for a fixture application with the published plugins, and then checks for every mutant that the
 * gate behaves as expected. A scoped mutant passes only if the decision is SCOPED, fewer tests than all are selected, and
 * a selected test fails. A boundary mutant passes only if the decision is FULL. A cross-check runs all tests without the
 * gate after that and requires that every test class that fails was selected. A generated mutant may have any decision,
 * but a SCOPED one gets the same cross-check.
 */
public final class ProveMutations {

    private static final Pattern SUITE =
            Pattern.compile("<testsuite name=\"([^\"]+)\"[^>]* failures=\"(\\d+)\" errors=\"(\\d+)\"");
    /** Of javac, joint compilation, and Gradle. Any other failure without a plan is not the fault of the mutant. */
    private static final Pattern NOT_COMPILING = Pattern.compile("Compilation failed; see the compiler|startup failed:");

    private enum Outcome { PASSED, FAILED, ESCAPED, NOT_COMPILING }

    private record Result(Mutant mutant, Outcome outcome, String problem, SortedMap<String, Object> data) {

        boolean passed() {
            return outcome == Outcome.PASSED || outcome == Outcome.NOT_COMPILING;
        }
    }

    /** All test classes with a report, and those of them with a failure. Nested classes count as their outer class. */
    private record Reports(SortedSet<String> all, SortedSet<String> red) {
    }

    private final Options options;
    private final Path root;
    private final Path work;
    private final Path logs;

    private ProveMutations(Options options) {
        this.options = options;
        this.root = options.root();
        this.work = options.work();
        this.logs = work.resolve("logs");
    }

    public static void main(String[] args) throws Exception {
        System.exit(new ProveMutations(Options.parse(args)).run() ? 0 : 1);
    }

    private boolean run() throws Exception {
        String app = options.app();
        String lane = options.lane();
        Path fixture = root.resolve("test-gate-fixtures").resolve(app);
        Workspace.delete(work);
        Files.createDirectories(logs);
        Workspace template =
                Workspace.fromFixture(root, app, work.resolve("template"), versions(lane, app), options.version());
        List<Mutant> all = options.generated()
                ? MutantGenerator.generate(template.file("")) : Mutant.read(fixture.resolve("mutants.json"));
        List<Mutant> mutants = options.choose(all);
        if (mutants.isEmpty()) {
            throw new IllegalArgumentException("No mutants in this shard");
        }
        System.out.printf("%d of %d mutants chosen%n", mutants.size(), all.size());

        long start = System.nanoTime();
        require(template.gradle(logs.resolve("baseline.log"), "-PtestGateCollect=true", "testGateMergeCoverage"),
                "baseline.log");
        System.out.printf("Baseline of %s on %s recorded in %d s%n", app, lane, seconds(start));

        // An unchanged tree must select nothing. Everything after this relies on it.
        require(template.gradle(logs.resolve("unchanged.log"), "testGatePlan"), "unchanged.log");
        Map<String, Object> unchanged = selection(template);
        if (!"SCOPED".equals(unchanged.get("decision")) || !tests(unchanged, "selectedTests").isEmpty()) {
            throw new IllegalStateException("The unchanged tree is not an empty SCOPED plan, see unchanged.log");
        }

        List<Result> results = runAll(template, mutants, Math.min(options.workers(), mutants.size()));
        long failed = results.stream().filter(result -> !result.passed()).count();
        SortedMap<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("app", app);
        document.put("lane", lane);
        document.put("versions", versions(lane, app));
        document.put("generated", options.generated());
        document.put("crossCheck", options.crossCheck());
        document.put("available", all.size());
        document.put("summary", summary(results));
        document.put("mutants", results.stream().map(Result::data).toList());
        CanonicalJson.writeFile(work.resolve("result.json"), document);
        results.stream().filter(result -> !result.passed()).forEach(result -> System.out.println(line(result)));
        System.out.println("Summary: " + document.get("summary"));
        System.out.printf("%d of %d mutants behaved as expected. Results: %s%n", results.size() - failed, results.size(),
                work.resolve("result.json"));
        return failed == 0;
    }

    private static SortedMap<String, Object> summary(List<Result> results) {
        SortedMap<String, Integer> decisions = new TreeMap<>();
        SortedMap<String, Integer> codes = new TreeMap<>();
        long percent = 0;
        int scoped = 0;
        for (Result result : results) {
            Map<String, Object> data = result.data();
            if (data.get("decision") == null) {
                continue;
            }
            decisions.merge(data.get("decision").toString(), 1, Integer::sum);
            if (data.get("decision").equals("SCOPED")) {
                scoped++;
                percent += 100L * (Integer) data.get("selected") / (Integer) data.get("total");
            } else {
                CanonicalJson.strings(new ArrayList<>((SortedSet<?>) data.get("reasonCodes")), "reasonCodes")
                        .forEach(code -> codes.merge(code, 1, Integer::sum));
            }
        }
        SortedMap<String, Object> summary = new TreeMap<>();
        summary.put("scoped", decisions.getOrDefault("SCOPED", 0));
        summary.put("full", decisions.getOrDefault("FULL", 0));
        summary.put("fullReasonCodes", codes);
        summary.put("escaped", count(results, Outcome.ESCAPED));
        summary.put("failed", count(results, Outcome.FAILED));
        summary.put("notCompiling", count(results, Outcome.NOT_COMPILING));
        summary.put("averageSelectedPercentOfScoped", scoped == 0 ? null : percent / scoped);
        return summary;
    }

    private static int count(List<Result> results, Outcome outcome) {
        return (int) results.stream().filter(result -> result.outcome() == outcome).count();
    }

    private List<Result> runAll(Workspace template, List<Mutant> mutants, int workers) throws Exception {
        BlockingQueue<Workspace> idle = new ArrayBlockingQueue<>(workers);
        for (int i = 0; i < workers; i++) {
            idle.add(template.copyTo(work.resolve("worker-" + i)));
        }
        AtomicInteger done = new AtomicInteger();
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<Result>> futures = new ArrayList<>();
            for (Mutant mutant : mutants) {
                futures.add(executor.submit(() -> {
                    Workspace workspace = idle.take();
                    Result result;
                    try {
                        result = check(workspace, mutant);
                    } catch (IOException | RuntimeException e) {
                        result = new Result(mutant, Outcome.FAILED, e.toString(), data(mutant));
                    } finally {
                        idle.add(workspace);
                    }
                    result.data().put("outcome", result.outcome().toString());
                    result.data().put("problem", result.problem());
                    System.out.printf("[%d/%d] %s%n", done.incrementAndGet(), mutants.size(), line(result));
                    return result;
                }));
            }
            List<Result> results = new ArrayList<>();
            for (Future<Result> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private Result check(Workspace workspace, Mutant mutant) throws IOException, InterruptedException {
        workspace.reset();
        // A plan or report of the previous mutant must never be mistaken for this one.
        Files.deleteIfExists(workspace.file("build/test-gate/selection.json"));
        Workspace.delete(workspace.file("build/test-results"));
        for (Mutant.Edit edit : mutant.edits()) {
            edit.apply(workspace.file("."));
        }
        boolean generated = mutant.expected().equals(MutantGenerator.GENERATED);
        boolean gated = mutant.expected().equals("SCOPED");
        long start = System.nanoTime();
        String name = mutant.id().replaceAll("[^\\w.-]", "_");
        String log = name + ".log";
        int exit = workspace.gradle(logs.resolve(log), gated ? "testGateVerify" : "testGatePlan");
        SortedMap<String, Object> data = data(mutant);
        data.put("seconds", seconds(start));
        if (!Files.exists(workspace.file("build/test-gate/selection.json"))) {
            if (generated && NOT_COMPILING.matcher(Files.readString(logs.resolve(log))).find()) {
                return new Result(mutant, Outcome.NOT_COMPILING, null, data);
            }
            return new Result(mutant, Outcome.FAILED, "no plan (does the mutant compile?), see " + log, data);
        }
        Map<String, Object> selection = selection(workspace);
        SortedSet<String> selected = tests(selection, "selectedTests");
        SortedSet<String> would = tests(selection, "wouldSelect");
        SortedSet<String> codes = new TreeSet<>();
        for (Object reason : CanonicalJson.array(selection.get("escalations"), "escalations")) {
            codes.add(CanonicalJson.string(CanonicalJson.object(reason, "escalations").get("code"), "code"));
        }
        SortedSet<String> red = reports(workspace).red();
        int total = baselineTests(workspace);
        String decision = CanonicalJson.string(selection.get("decision"), "decision");
        data.put("decision", decision);
        data.put("reasonCodes", codes);
        data.put("escalations", selection.get("escalations"));
        data.put("selected", selected.size());
        data.put("total", total);
        data.put("failedTests", red);

        String problem = null;
        if (!generated && !mutant.expected().equals(decision)) {
            problem = "decided " + decision + " " + codes + ", see " + log;
        } else if (decision.equals("SCOPED") && !selected.equals(would)) {
            problem = "a SCOPED plan must run exactly what it would select";
        } else if (!gated && exit != 0) {
            problem = "the plan failed, see " + log;
        } else if (gated && red.isEmpty()) {
            return new Result(mutant, Outcome.ESCAPED, "no selected test failed, see " + log, data);
        } else if (gated && exit == 0) {
            return new Result(mutant, Outcome.ESCAPED, "the gate passed with failed tests, see " + log, data);
        } else if (gated && selected.size() >= total) {
            problem = "selected everything";
        } else if (gated && !would.containsAll(mutant.killedBy())) {
            problem = "does not select every test that the mutant breaks: " + without(mutant.killedBy(), would);
        }
        if (problem == null && decision.equals("SCOPED") && (generated || options.crossCheck())) {
            return crossCheck(workspace, mutant, would, name + ".full.log", data);
        }
        return new Result(mutant, problem == null ? Outcome.PASSED : Outcome.FAILED, problem, data);
    }

    /** Runs all tests without the gate, which acts only if its own tasks run, and compares the failures. */
    private Result crossCheck(Workspace workspace, Mutant mutant, SortedSet<String> would, String log,
            SortedMap<String, Object> data) throws IOException, InterruptedException {
        // The gated run may have failed in the same classes: only new reports count, and none from a cache.
        Workspace.delete(workspace.file("build/test-results"));
        Map<String, Object> inventory = inventory(workspace);
        List<String> arguments = new ArrayList<>(inventory.keySet());
        arguments.addAll(List.of("--continue", "--no-build-cache"));
        long start = System.nanoTime();
        int exit = workspace.gradle(logs.resolve(log), arguments.toArray(String[]::new));
        Reports reports = reports(workspace);
        data.put("fullRunSeconds", seconds(start));
        data.put("fullRunFailedTests", reports.red());

        SortedSet<String> known = new TreeSet<>();
        inventory.values().forEach(tests -> known.addAll(CanonicalJson.object(tests, "inventory").keySet()));
        SortedSet<String> missing = without(known, reports.all());
        SortedSet<String> escaped = without(reports.red(), would);
        data.put("escapedTests", escaped);
        if (!escaped.isEmpty()) {
            return new Result(mutant, Outcome.ESCAPED,
                    "these tests fail in a complete run but are not selected: " + escaped + ", see " + log, data);
        }
        String problem = null;
        if (!missing.isEmpty()) {
            problem = "the complete run has no report of " + missing + ", see " + log;
        } else if ((exit == 0) != reports.red().isEmpty()) {
            problem = "the exit code of the complete run does not match its reports, see " + log;
        }
        return new Result(mutant, problem == null ? Outcome.PASSED : Outcome.FAILED, problem, data);
    }

    private static SortedSet<String> without(SortedSet<String> names, SortedSet<String> removed) {
        SortedSet<String> result = new TreeSet<>(names);
        result.removeAll(removed);
        return result;
    }

    private static SortedMap<String, Object> data(Mutant mutant) {
        SortedMap<String, Object> data = new TreeMap<>();
        data.put("id", mutant.id());
        data.put("category", mutant.category());
        data.put("expected", mutant.expected());
        return data;
    }

    private static String line(Result result) {
        Map<String, Object> data = result.data();
        if (data.get("decision") == null) {
            return String.format("%-13s %-34s%s", result.outcome(), result.mutant().id(),
                    result.problem() == null ? "" : " <- " + result.problem());
        }
        return String.format("%-13s %-34s %-6s %s/%s selected, red %s%s%s%s", result.outcome(), result.mutant().id(),
                data.get("decision"), data.get("selected"), data.get("total"), data.get("failedTests"),
                data.get("decision").equals("FULL") ? ", reasons " + data.get("reasonCodes") : "",
                data.containsKey("fullRunFailedTests") ? ", red in a complete run " + data.get("fullRunFailedTests") : "",
                result.problem() == null ? "" : " <- " + result.problem());
    }

    private static Map<String, Object> selection(Workspace workspace) throws IOException {
        return CanonicalJson.readFile(workspace.file("build/test-gate/selection.json"));
    }

    private static SortedSet<String> tests(Map<String, Object> selection, String member) {
        SortedSet<String> result = new TreeSet<>();
        CanonicalJson.object(selection.get(member), member)
                .forEach((task, tests) -> result.addAll(CanonicalJson.strings(tests, member)));
        return result;
    }

    private static Map<String, Object> inventory(Workspace workspace) throws IOException {
        Map<String, Object> coverage = CanonicalJson.readFile(workspace.file(".test-gate/baseline/coverage.json"));
        return CanonicalJson.object(coverage.get("inventory"), "inventory");
    }

    private static int baselineTests(Workspace workspace) throws IOException {
        return inventory(workspace).values().stream()
                .mapToInt(tests -> CanonicalJson.object(tests, "inventory").size()).sum();
    }

    /** Read independently of the engine, so that the proof does not depend on the code that it checks. */
    private static Reports reports(Workspace workspace) throws IOException {
        Reports result = new Reports(new TreeSet<>(), new TreeSet<>());
        Path directory = workspace.file("build/test-results");
        if (!Files.exists(directory)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                Matcher matcher = SUITE.matcher(Files.readString(file));
                if (matcher.find()) {
                    String name = matcher.group(1);
                    int nested = name.indexOf('$');
                    name = nested < 0 ? name : name.substring(0, nested);
                    result.all().add(name);
                    if (!(matcher.group(2).equals("0") && matcher.group(3).equals("0"))) {
                        result.red().add(name);
                    }
                }
            }
        }
        return result;
    }

    private Map<String, String> versions(String lane, String app) throws IOException {
        Properties lanes = new Properties();
        try (InputStream in = Files.newInputStream(root.resolve("test-gate-fixtures/lanes.properties"))) {
            lanes.load(in);
        }
        SortedMap<String, String> result = new TreeMap<>();
        for (String name : List.of("grails", "groovy", "spock", "junit")) {
            result.put(name + "Version", required(lanes, lane + "." + name));
        }
        result.put("springBootVersion",
                required(lanes, lane + (app.equals("grails-app") ? ".grailsSpringBoot" : ".springBoot")));
        return result;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing in lanes.properties: " + key);
        }
        return value;
    }

    private void require(int exit, String log) {
        if (exit != 0) {
            throw new IllegalStateException("Gradle failed, see " + logs.resolve(log));
        }
    }

    private static long seconds(long start) {
        return (System.nanoTime() - start) / 1_000_000_000L;
    }
}
