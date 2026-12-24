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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Records a baseline for a fixture application with the published plugins, and then checks for every mutant that the
 * gate behaves as expected. A scoped mutant passes only if the decision is SCOPED, fewer tests than all are selected, and
 * a selected test fails. A boundary mutant passes only if the decision is FULL.
 */
public final class ProveMutations {

    private static final Pattern SUITE =
            Pattern.compile("<testsuite name=\"([^\"]+)\"[^>]* failures=\"(\\d+)\" errors=\"(\\d+)\"");

    private record Result(Mutant mutant, boolean passed, String problem, SortedMap<String, Object> data) {
    }

    private final Path root;
    private final Path work;
    private final Path logs;

    private ProveMutations(Path root, Path work) {
        this.root = root;
        this.work = work;
        this.logs = work.resolve("logs");
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path work = Path.of(args[6]);
        boolean passed = new ProveMutations(root, work)
                .run(args[1], args[2], args[3], Integer.parseInt(args[4]), args[5]);
        System.exit(passed ? 0 : 1);
    }

    private boolean run(String version, String app, String lane, int workers, String only) throws Exception {
        List<Mutant> mutants = new ArrayList<>(
                Mutant.read(root.resolve("test-gate-fixtures").resolve(app).resolve("mutants.json")));
        if (!only.isEmpty()) {
            List<String> ids = List.of(only.split(","));
            mutants.removeIf(mutant -> !ids.contains(mutant.id()));
            if (mutants.size() != ids.size()) {
                throw new IllegalArgumentException("Unknown mutant in " + only);
            }
        }
        Workspace.delete(work);
        Files.createDirectories(logs);

        Workspace template = Workspace.fromFixture(root, app, work.resolve("template"), versions(lane, app), version);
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

        List<Result> results = runAll(template, mutants, Math.min(workers, mutants.size()));
        results.forEach(result -> System.out.println(line(result)));
        long failed = results.stream().filter(result -> !result.passed()).count();
        SortedMap<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("app", app);
        document.put("lane", lane);
        document.put("versions", versions(lane, app));
        document.put("mutants", results.stream().map(Result::data).toList());
        CanonicalJson.writeFile(work.resolve("result.json"), document);
        System.out.printf("%d of %d mutants behaved as expected. Results: %s%n", results.size() - failed, results.size(),
                work.resolve("result.json"));
        return failed == 0;
    }

    private List<Result> runAll(Workspace template, List<Mutant> mutants, int workers) throws Exception {
        BlockingQueue<Workspace> idle = new ArrayBlockingQueue<>(workers);
        for (int i = 0; i < workers; i++) {
            idle.add(template.copyTo(work.resolve("worker-" + i)));
        }
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<Result>> futures = new ArrayList<>();
            for (Mutant mutant : mutants) {
                futures.add(executor.submit(() -> {
                    Workspace workspace = idle.take();
                    try {
                        return check(workspace, mutant);
                    } catch (IOException | RuntimeException e) {
                        return new Result(mutant, false, e.toString(), data(mutant));
                    } finally {
                        idle.add(workspace);
                    }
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
        boolean scoped = mutant.expected().equals("SCOPED");
        long start = System.nanoTime();
        String log = mutant.id() + ".log";
        int exit = workspace.gradle(logs.resolve(log), scoped ? "testGateVerify" : "testGatePlan");
        SortedMap<String, Object> data = data(mutant);
        data.put("seconds", seconds(start));
        if (!Files.exists(workspace.file("build/test-gate/selection.json"))) {
            return new Result(mutant, false, "no plan (does the mutant compile?), see " + log, data);
        }
        Map<String, Object> selection = selection(workspace);
        SortedSet<String> selected = tests(selection, "selectedTests");
        SortedSet<String> would = tests(selection, "wouldSelect");
        SortedSet<String> codes = new TreeSet<>();
        for (Object reason : CanonicalJson.array(selection.get("escalations"), "escalations")) {
            codes.add(CanonicalJson.string(CanonicalJson.object(reason, "escalations").get("code"), "code"));
        }
        SortedSet<String> red = failedTests(workspace);
        int total = baselineTests(workspace);
        data.put("decision", selection.get("decision"));
        data.put("reasonCodes", codes);
        data.put("selected", selected.size());
        data.put("total", total);
        data.put("failedTests", red);

        String problem = null;
        if (!mutant.expected().equals(selection.get("decision"))) {
            problem = "decided " + selection.get("decision") + " " + codes + ", see " + log;
        } else if (scoped && red.isEmpty()) {
            problem = "ESCAPED: no selected test failed, see " + log;
        } else if (scoped && exit == 0) {
            problem = "ESCAPED: the gate passed with failed tests, see " + log;
        } else if (scoped && selected.size() >= total) {
            problem = "selected everything";
        } else if (scoped && !would.containsAll(mutant.killedBy())) {
            SortedSet<String> missed = new TreeSet<>(mutant.killedBy());
            missed.removeAll(would);
            problem = "does not select every test that the mutant breaks: " + missed;
        } else if (!scoped && exit != 0) {
            problem = "the plan failed, see " + log;
        }
        return new Result(mutant, problem == null, problem, data);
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
        return String.format("%-4s %-34s %-6s %s/%s selected, red %s%s", result.passed() ? "ok" : "FAIL",
                result.mutant().id(), data.get("decision"), data.get("selected"), data.get("total"),
                data.get("failedTests"), result.problem() == null ? "" : " <- " + result.problem());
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

    private static int baselineTests(Workspace workspace) throws IOException {
        Map<String, Object> coverage = CanonicalJson.readFile(workspace.file(".test-gate/baseline/coverage.json"));
        return CanonicalJson.object(coverage.get("inventory"), "inventory").values().stream()
                .mapToInt(tests -> CanonicalJson.object(tests, "inventory").size()).sum();
    }

    /** Read independently of the engine, so that the proof does not depend on the code that it checks. */
    private static SortedSet<String> failedTests(Workspace workspace) throws IOException {
        SortedSet<String> result = new TreeSet<>();
        Path reports = workspace.file("build/test-results");
        if (!Files.exists(reports)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(reports)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                Matcher matcher = SUITE.matcher(Files.readString(file));
                if (matcher.find() && !(matcher.group(2).equals("0") && matcher.group(3).equals("0"))) {
                    result.add(matcher.group(1));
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
