package com.triumphinteractive.testgate.proof;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * a selected test fails, which the receipt of the gate must report: a build can also fail for other reasons. A boundary
 * mutant passes only if the decision is FULL. A change that no test has to do with passes only if the decision is
 * SCOPED, no test is selected, and a complete run is green. A cross-check runs all tests without the
 * gate after that and requires that every test class that fails was selected. A generated mutant may have any decision,
 * but a SCOPED one gets the same cross-check.
 *
 * <p>With an archive, a complete run that an earlier proof made of the same mutant can stand in for a new one, see
 * {@link CompleteRuns}.
 */
public final class ProveMutations {

    private static final Pattern SUITE =
            Pattern.compile("<testsuite name=\"([^\"]+)\"[^>]* failures=\"(\\d+)\" errors=\"(\\d+)\"");
    /** Of javac, joint compilation, and Gradle. Any other failure without a plan is not the fault of the mutant. */
    private static final Pattern NOT_COMPILING = Pattern.compile("Compilation failed; see the compiler|startup failed:");
    private static final String RECEIPT = "build/test-gate/receipt.json";

    /** The reason that Gradle gives for a failed build, up to the first empty line. A line can end with CR LF. */
    private static final Pattern CAUSE =
            Pattern.compile("\\* What went wrong:\\R(.+?)(?:(?>\\R)\\h*(?>\\R)|\\z)", Pattern.DOTALL);

    /** What Gradle prints if the process of its daemon is gone. The build then says nothing about the mutant. */
    private static final String LOST_DAEMON = "Gradle build daemon disappeared unexpectedly";

    /** One try of a mutant. */
    interface Attempt {
        Result run() throws IOException, InterruptedException;
    }

    /** A run of all tests that takes place now. */
    interface Live {
        CompleteRuns.Run run() throws IOException, InterruptedException;
    }

    enum Outcome {
        PASSED, FAILED, ESCAPED, NOT_COMPILING;

        /** Any other one makes the proof red. */
        boolean passes() {
            return this == PASSED || this == NOT_COMPILING;
        }
    }

    /** Why a gated build does not count as a kill. */
    record Verdict(Outcome outcome, String problem) {
    }

    record Result(Mutant mutant, Outcome outcome, String problem, SortedMap<String, Object> data) {

        boolean passed() {
            return outcome.passes();
        }
    }

    /**
     * All test classes with a report, and those of them with a failure, each with its task: the same class can pass in one
     * task and fail in another. Nested classes count as their outer class.
     */
    record Reports(SortedSet<String> all, SortedSet<String> red) {
    }

    private final Options options;
    private final Path root;
    private final Path work;
    private final Path logs;
    private Revision revision;
    /** Null to run everything here and now. */
    private CompleteRuns archive;
    private SortedSet<String> controls = new TreeSet<>();
    /** Of the complete runs. Null for the one of this process. */
    private SortedMap<String, String> environment;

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
        revision = Revision.of(root);
        System.out.printf("Mutants of %s on %s at %s%n", app, lane, revision);
        Path fixture = root.resolve("test-gate-fixtures").resolve(app);
        Workspace.delete(work);
        Files.createDirectories(logs);
        Workspace template =
                Workspace.fromFixture(root, app, work.resolve("template"), Lanes.versions(root, lane, app),
                        options.version());
        List<Mutant> all = options.generated()
                ? MutantGenerator.generate(template.file("")) : Mutant.read(fixture.resolve("mutants.json"));
        List<Mutant> mutants = options.choose(all);
        if (mutants.isEmpty()) {
            throw new IllegalArgumentException("No mutants in this shard");
        }
        System.out.printf("%d of %d mutants chosen%n", mutants.size(), all.size());

        long start = System.nanoTime();
        if (options.recordingParts() > 1) {
            new SplitRecording(template, work, logs).record(options.recordingParts());
        } else {
            require(template.gradle(logs.resolve("baseline.log"), "-PtestGateCollect=true", "testGateMergeCoverage"),
                    "baseline.log");
        }
        System.out.printf("Baseline of %s on %s recorded in %d s%n", app, lane, seconds(start));

        // An unchanged tree must select nothing. Everything after this relies on it.
        require(template.gradle(logs.resolve("unchanged.log"), "testGatePlan"), "unchanged.log");
        Map<String, Object> unchanged = selection(template);
        if (!"SCOPED".equals(unchanged.get("decision")) || !tests(unchanged, "selectedTests").isEmpty()) {
            throw new IllegalStateException("The unchanged tree is not an empty SCOPED plan, see unchanged.log");
        }

        if (options.archive() != null) {
            useArchive(template, mutants);
        }
        int workers = Math.min(options.workers(), mutants.size());
        List<Result> results = runAll(template, mutants, workers);
        long failed = results.stream().filter(result -> !result.passed()).count();
        SortedMap<String, Object> document = new TreeMap<>();
        document.put("schemaVersion", 1);
        document.put("app", app);
        document.put("lane", lane);
        document.put("versions", Lanes.versions(root, lane, app));
        revision.addTo(document);
        document.put("generated", options.generated());
        document.put("crossCheck", options.crossCheck());
        document.put("recordingParts", options.recordingParts());
        document.put("available", all.size());
        document.put("workers", workers);
        document.put("controls", controls);
        document.put("summary", summary(results));
        document.put("mutants", results.stream().map(Result::data).toList());
        CanonicalJson.writeFile(work.resolve("result.json"), document);
        results.stream().filter(result -> !result.passed()).forEach(result -> System.out.println(line(result)));
        Map<String, Object> summary = CanonicalJson.object(document.get("summary"), "summary");
        System.out.println("Summary: " + summary);
        System.out.printf("Evidence for the selection: %s SCOPED mutants that broke a test. %s SCOPED mutants broke none, "
                + "and for %s FULL mutants only the decision was checked.%n", summary.get("scopedThatBrokeATest"),
                summary.get("scopedThatBrokeNoTest"), summary.get("full"));
        System.out.printf("Complete runs: %s live, %s reused, by commit %s. %s archived ones were repeated as a "
                + "control.%n", summary.get("completeRunsLive"), summary.get("completeRunsReused"),
                summary.get("reusedFrom"), summary.get("controls"));
        System.out.printf("%d of %d mutants behaved as expected. Results: %s%n", results.size() - failed, results.size(),
                work.resolve("result.json"));
        return failed == 0;
    }

    private void useArchive(Workspace template, List<Mutant> mutants) throws IOException {
        if (revision.dirty()) {
            // The commit would not say what an entry was made with.
            throw new IllegalStateException("-PproofArchive needs a checkout without changes");
        }
        environment = Workspace.environment(System::getenv);
        archive = new CompleteRuns(options.archive(),
                Influences.of(root, template.file(""), options.version(), environment));
        if (options.generated() || options.crossCheck()) {
            controls = archive.controls(mutants, inventory(template).keySet(), revision.commit());
        }
        System.out.printf("Archive %s, live controls: %s%n", options.archive(), controls);
    }

    /**
     * Only a {@code SCOPED} mutant that broke a test says something about the selection. One that broke none passes
     * with every selection, and for {@code FULL} no test runs. So both are counted apart.
     */
    static SortedMap<String, Object> summary(List<Result> results) {
        SortedMap<String, Integer> decisions = new TreeMap<>();
        SortedMap<String, Integer> codes = new TreeMap<>();
        long percent = 0;
        int scoped = 0;
        int broke = 0;
        for (Result result : results) {
            Map<String, Object> data = result.data();
            if (data.get("decision") == null) {
                continue;
            }
            decisions.merge(data.get("decision").toString(), 1, Integer::sum);
            if (data.get("decision").equals("SCOPED")) {
                scoped++;
                broke += Stream.of("failedTests", "fullRunFailedTests").map(data::get)
                        .anyMatch(tests -> tests instanceof SortedSet<?> red && !red.isEmpty()) ? 1 : 0;
                percent += 100L * (Integer) data.get("selected") / (Integer) data.get("total");
            } else {
                CanonicalJson.strings(new ArrayList<>((SortedSet<?>) data.get("reasonCodes")), "reasonCodes")
                        .forEach(code -> codes.merge(code, 1, Integer::sum));
            }
        }
        SortedMap<String, Object> summary = new TreeMap<>();
        summary.put("scoped", decisions.getOrDefault("SCOPED", 0));
        summary.put("scopedThatBrokeATest", broke);
        summary.put("scopedThatBrokeNoTest", scoped - broke);
        summary.put("full", decisions.getOrDefault("FULL", 0));
        summary.put("fullReasonCodes", codes);
        summary.put("escaped", count(results, Outcome.ESCAPED));
        summary.put("failed", count(results, Outcome.FAILED));
        summary.put("notCompiling", count(results, Outcome.NOT_COMPILING));
        summary.put("repeatedAfterALostDaemon", idsWith(results, "repeated"));
        SortedMap<String, Integer> reused = new TreeMap<>();
        results.forEach(result -> {
            if (result.data().get("reusedFrom") instanceof String commit) {
                reused.merge(commit, 1, Integer::sum);
            }
        });
        summary.put("completeRunsLive", idsWith(results, "fullRunSeconds").size());
        summary.put("completeRunsReused", reused.values().stream().mapToInt(Integer::intValue).sum());
        summary.put("reusedFrom", reused);
        summary.put("controls", idsWith(results, "control").size());
        summary.put("averageSelectedPercentOfScoped", scoped == 0 ? null : percent / scoped);
        return summary;
    }

    private static List<Object> idsWith(List<Result> results, String member) {
        return results.stream().map(Result::data).filter(data -> data.containsKey(member)).map(data -> data.get("id"))
                .toList();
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
                        result = repeatedAfterALoss(logs, logName(mutant), () -> attempt(workspace, mutant));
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

    private Result attempt(Workspace workspace, Mutant mutant) throws InterruptedException {
        try {
            return check(workspace, mutant);
        } catch (IOException | RuntimeException e) {
            return new Result(mutant, Outcome.FAILED, e.toString(), data(mutant));
        }
    }

    /**
     * Repeats a failed mutant once if the daemon of one of its builds disappeared, for example because another program
     * ended it. The result names the first attempt, and its logs stay. A second loss is a failure like any other, and
     * a mutant that escaped is never repeated: what it showed holds without the rest of the build.
     */
    static Result repeatedAfterALoss(Path logs, String name, Attempt attempt) throws IOException, InterruptedException {
        Result first = attempt.run();
        if (first.outcome() != Outcome.FAILED) {
            return first;
        }
        List<Path> written = Stream.of(name + ".log", name + ".full.log").map(logs::resolve).filter(Files::exists)
                .toList();
        boolean lost = false;
        for (Path log : written) {
            lost |= lostADaemon(log);
        }
        if (!lost) {
            return first;
        }
        List<String> kept = new ArrayList<>();
        for (Path log : written) {
            String voided = "void-" + log.getFileName();
            Files.move(log, logs.resolve(voided));
            kept.add(voided);
        }
        Result second = attempt.run();
        second.data().put("repeated", new TreeMap<>(Map.of("reason", LOST_DAEMON, "firstProblem",
                String.valueOf(first.problem()), "firstLogs", kept)));
        return second;
    }

    private static boolean lostADaemon(Path log) throws IOException {
        // Any byte is a character here: a log has the encoding of the machine.
        return Files.readString(log, StandardCharsets.ISO_8859_1).contains(LOST_DAEMON);
    }

    private static String logName(Mutant mutant) {
        return mutant.id().replaceAll("[^\\w.-]", "_");
    }

    private Result check(Workspace workspace, Mutant mutant) throws IOException, InterruptedException {
        workspace.reset();
        // A plan, report, or receipt of the previous mutant must never be mistaken for this one.
        Files.deleteIfExists(workspace.projectFile("build/test-gate/selection.json"));
        Files.deleteIfExists(workspace.projectFile(RECEIPT));
        Workspace.delete(workspace.projectFile("build/test-results"));
        for (Mutant.Edit edit : mutant.edits()) {
            edit.apply(workspace.file("."));
        }
        boolean generated = mutant.expected().equals(MutantGenerator.GENERATED);
        boolean gated = mutant.expected().equals("SCOPED");
        boolean nothing = mutant.expected().equals(Mutant.NOTHING);
        long start = System.nanoTime();
        String name = logName(mutant);
        String log = name + ".log";
        int exit = workspace.gradle(logs.resolve(log), gated ? "testGateVerify" : "testGatePlan");
        SortedMap<String, Object> data = data(mutant);
        data.put("seconds", seconds(start));
        if (!Files.exists(workspace.projectFile("build/test-gate/selection.json"))) {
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
        Reports reports = reports(workspace);
        SortedSet<String> red = reports.red();
        int total = baselineTests(workspace);
        String decision = CanonicalJson.string(selection.get("decision"), "decision");
        data.put("decision", decision);
        data.put("reasonCodes", codes);
        data.put("escalations", selection.get("escalations"));
        // Everything that the plan chose, and why, so that the plans of two versions can be compared.
        for (String member : List.of("selectedTests", "wouldSelect", "testReasons")) {
            data.put(member, selection.get(member));
        }
        data.put("selected", selected.size());
        data.put("total", total);
        data.put("failedTests", red);

        String problem = null;
        Verdict verdict = null;
        if (!generated && !(nothing ? "SCOPED" : mutant.expected()).equals(decision)) {
            problem = "decided " + decision + " " + codes + ", see " + log;
        } else if (nothing && !selected.isEmpty()) {
            problem = "selected " + selected + " for a change that no test has to do with";
        } else if (decision.equals("SCOPED") && !selected.equals(would)) {
            problem = "a SCOPED plan must run exactly what it would select";
        } else if (!gated && exit != 0) {
            problem = "the plan failed, see " + log;
        } else if (gated && (verdict = noKill(workspace, logs.resolve(log), exit, selection, reports)) != null) {
            return new Result(mutant, verdict.outcome(), verdict.problem() + ", see " + log, data);
        } else if (gated && selected.size() >= total) {
            problem = "selected everything";
        } else {
            problem = gated ? notKilledBy(mutant.killedBy(), classes(would), classes(red)) : null;
        }
        // A control runs for a FULL decision, too. All tests are selected then, so only the archive can be wrong.
        if (problem == null && (decision.equals("SCOPED") && (generated || nothing || options.crossCheck())
                || controls.contains(mutant.id()))) {
            Path full = logs.resolve(name + ".full.log");
            return crossCheck(archive, controls.contains(mutant.id()), mutant, inventory(workspace), selected, full,
                    data, () -> runAllTests(workspace, full, data));
        }
        return new Result(mutant, problem == null ? Outcome.PASSED : Outcome.FAILED, problem, data);
    }

    /**
     * A mutant has escaped if the gate had its say and the mutant got through. A gate build that ended without a
     * receipt, for example because its daemon was killed, has shown nothing about the mutant, whatever the reports say
     * by then: it has failed, with the cause that the log names.
     *
     * @return why the gated build is no kill, or null
     */
    static Verdict noKill(Workspace workspace, Path log, int exit, Map<String, Object> selection, Reports reports)
            throws IOException {
        if (!Files.exists(workspace.projectFile(RECEIPT))) {
            Matcher cause = CAUSE.matcher(Files.readString(log));
            return new Verdict(Outcome.FAILED, "the gate build ended without a receipt ("
                    + (cause.find() ? cause.group(1).strip().replaceAll("\\s+", " ") : "its log names no cause")
                    + "), so it says nothing about the mutant");
        }
        if (reports.red().isEmpty()) {
            return new Verdict(Outcome.ESCAPED, "no selected test failed");
        }
        if (exit == 0) {
            return new Verdict(Outcome.ESCAPED, "the gate passed with failed tests");
        }
        String unreported = unreported(workspace, selection, reports);
        return unreported == null ? null : new Verdict(Outcome.FAILED, unreported);
    }

    /**
     * The tests that a mutant is known to break must be red, and not only selected: a kill by another test would
     * hide that one of them passes, or did not run.
     *
     * @param killedBy test classes that the mutant breaks
     * @param selected test classes of the plan
     * @param red      test classes that failed
     * @return what is wrong, or null
     */
    static String notKilledBy(SortedSet<String> killedBy, SortedSet<String> selected, SortedSet<String> red) {
        SortedSet<String> unselected = without(killedBy, selected);
        if (!unselected.isEmpty()) {
            return "does not select every test that the mutant breaks: " + unselected;
        }
        SortedSet<String> green = without(killedBy, red);
        return green.isEmpty() ? null : "these tests are selected and must fail with the mutant, but did not: " + green;
    }

    /** Runs all tests without the gate, which acts only if its own tasks run. */
    private CompleteRuns.Run runAllTests(Workspace workspace, Path log, SortedMap<String, Object> data)
            throws IOException, InterruptedException {
        // The gated run may have failed in the same classes: only new reports count, and none from a cache.
        Workspace.delete(workspace.projectFile("build/test-results"));
        List<String> arguments = new ArrayList<>(inventory(workspace).keySet());
        arguments.addAll(List.of("--continue", "--no-build-cache"));
        long start = System.nanoTime();
        int exit = workspace.gradle(log, environment, arguments.toArray(String[]::new));
        Reports reports = reports(workspace);
        data.put("fullRunSeconds", seconds(start));
        return new CompleteRuns.Run(reports.all(), reports.red(), exit, revision.commit());
    }

    /**
     * Compares the selection with a complete run. An archived one can only confirm the selection: whatever else it
     * would say is settled by a live one. For a control both run, and the two must agree. A live run that lost its
     * daemon never confirms anything, even if every report was there by then.
     *
     * @param archive null to run live and keep nothing
     */
    static Result crossCheck(CompleteRuns archive, boolean control, Mutant mutant, Map<String, Object> inventory,
            SortedSet<String> selected, Path log, SortedMap<String, Object> data, Live live)
            throws IOException, InterruptedException {
        SortedSet<String> known = new TreeSet<>();
        inventory.forEach((task, tests) ->
                CanonicalJson.object(tests, "inventory").keySet().stream()
                        .filter(test -> !mutant.deletes(test)).forEach(test -> known.add(id(task, test))));
        CompleteRuns.Run archived = archive == null ? null : archive.find(mutant, inventory.keySet());
        if (archived != null && !control) {
            Result result = compare(mutant, archived, known, selected, "the archive", data);
            if (result.passed()) {
                data.put("reusedFrom", archived.commit());
                return result;
            }
        }
        CompleteRuns.Run now = live.run();
        Result result = compare(mutant, now, known, selected, log.getFileName().toString(), data);
        if (lostADaemon(log)) {
            return result.outcome() == Outcome.ESCAPED ? result : new Result(mutant, Outcome.FAILED,
                    "the complete run lost its daemon, see " + log.getFileName(), data);
        }
        if (archived == null) {
            if (archive != null && now.isComplete(known)) {
                archive.store(mutant, inventory.keySet(), now);
            }
            return result;
        }
        if (control) {
            data.put("control", now.sameAs(archived));
        }
        return now.sameAs(archived) || result.outcome() == Outcome.ESCAPED ? result
                : new Result(mutant, Outcome.FAILED, "the archived run of " + archived.commit() + " "
                        + archived.describe() + ", and this one " + now.describe()
                        + ", so no reused run of this proof counts, see " + log.getFileName(), data);
    }

    /** @param log where the run is described */
    static Result compare(Mutant mutant, CompleteRuns.Run run, SortedSet<String> known, SortedSet<String> selected,
            String log, SortedMap<String, Object> data) {
        SortedSet<String> escaped = without(run.red(), selected);
        data.put("fullRunFailedTests", run.red());
        data.put("escapedTests", escaped);
        if (!escaped.isEmpty()) {
            return new Result(mutant, Outcome.ESCAPED,
                    "these tests fail in a complete run but are not selected: " + escaped + ", see " + log, data);
        }
        SortedSet<String> missing = without(known, run.all());
        String problem = null;
        if (!missing.isEmpty()) {
            problem = "the complete run has no report of " + missing + ", see " + log;
        } else if (!run.isComplete(known)) {
            problem = "the exit code of the complete run does not match its reports, see " + log;
        }
        return new Result(mutant, problem == null ? Outcome.PASSED : Outcome.FAILED, problem, data);
    }

    private static SortedSet<String> without(SortedSet<String> names, SortedSet<String> removed) {
        SortedSet<String> result = new TreeSet<>(names);
        result.removeAll(removed);
        return result;
    }

    private static String id(String task, String test) {
        return task + " " + test;
    }

    private static SortedSet<String> classes(SortedSet<String> ids) {
        SortedSet<String> result = new TreeSet<>();
        ids.forEach(id -> result.add(id.substring(id.indexOf(' ') + 1)));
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
        String repeated = (data.containsKey("repeated") ? ", repeated after a lost daemon" : "")
                + (data.containsKey("reusedFrom") ? ", complete run of " + data.get("reusedFrom") : "");
        if (data.get("decision") == null) {
            return String.format("%-13s %-34s%s%s", result.outcome(), result.mutant().id(), repeated,
                    result.problem() == null ? "" : " <- " + result.problem());
        }
        return String.format("%-13s %-34s %-6s %s/%s selected, red %s%s%s%s%s", result.outcome(), result.mutant().id(),
                data.get("decision"), data.get("selected"), data.get("total"), data.get("failedTests"),
                data.get("decision").equals("FULL") ? ", reasons " + data.get("reasonCodes") : "",
                data.containsKey("fullRunFailedTests") ? ", red in a complete run " + data.get("fullRunFailedTests") : "",
                repeated, result.problem() == null ? "" : " <- " + result.problem());
    }

    private static Map<String, Object> selection(Workspace workspace) throws IOException {
        return CanonicalJson.readFile(workspace.projectFile("build/test-gate/selection.json"));
    }

    static SortedSet<String> tests(Map<String, Object> selection, String member) {
        SortedSet<String> result = new TreeSet<>();
        CanonicalJson.object(selection.get(member), member)
                .forEach((task, tests) ->
                        CanonicalJson.strings(tests, member).forEach(test -> result.add(id(task, test))));
        return result;
    }

    /**
     * A build can fail for other reasons than its tests, and the reports are red all the same. A mutant counts as
     * killed only if a test that the plan selected is red, in the task that it was selected for, and the gate itself
     * said so, and for no other reason: its receipt belongs to this plan, has failed, and names the same tests as
     * failed, every selected class of every task has a report, and the receipt has no problem that is not a failed
     * test. A test task that did not run, or a selected class without a result, fails the gate as well, and must not
     * pass for a kill next to a test that happens to fail. Each of these is asked here, whatever the caller asks.
     *
     * @return what is wrong, or null
     */
    static String unreported(Workspace workspace, Map<String, Object> selection, Reports reports)
            throws IOException {
        SortedSet<String> red = reports.red();
        if (red.isEmpty()) {
            return "the build failed, but no report of a test is red";
        }
        // Not from the receipt: the proof reads the plan and the reports itself.
        SortedSet<String> selected = tests(selection, "selectedTests");
        SortedSet<String> unselected = without(red, selected);
        if (!unselected.isEmpty()) {
            return "tests failed that the plan did not select: " + unselected;
        }
        if (!Files.exists(workspace.projectFile(RECEIPT))) {
            return "the build failed, but the gate wrote no receipt";
        }
        SortedSet<String> notRun = without(selected, reports.all());
        notRun.removeAll(tests(selection, "mayNotRun"));
        if (!notRun.isEmpty()) {
            return "the plan selected " + notRun + ", but they have no report";
        }
        Map<String, Object> receipt = CanonicalJson.readFile(workspace.projectFile(RECEIPT));
        if (!"FAILED".equals(receipt.get("outcome")) || !selection.get("planId").equals(receipt.get("planId"))) {
            return "the build failed, but the receipt of the plan does not say so";
        }
        SortedSet<String> reported = new TreeSet<>();
        CanonicalJson.object(receipt.get("executedInventory"), "executedInventory").forEach((task, tests) ->
                CanonicalJson.object(tests, task).forEach((test, counts) -> {
                    if (CanonicalJson.number(CanonicalJson.object(counts, test).get("failed"), "failed") > 0) {
                        reported.add(id(task, test));
                    }
                }));
        if (!reported.equals(red)) {
            return "the gate reported " + reported + " as failed, but the reports say " + red;
        }
        SortedSet<String> others = new TreeSet<>();
        SortedSet<String> failed = new TreeSet<>();
        for (Object problem : CanonicalJson.array(receipt.get("problems"), "problems")) {
            Map<String, Object> entry = CanonicalJson.object(problem, "problems");
            if ("TEST_FAILED".equals(entry.get("code"))) {
                failed.add(String.valueOf(entry.get("subject")));
            } else {
                others.add(entry.get("code") + " (" + entry.get("subject") + ")");
            }
        }
        if (!others.isEmpty()) {
            return "the gate failed for more than failed tests: " + others;
        }
        // The problem names the class. The task is in the inventory above.
        return failed.equals(classes(red)) ? null
                : "the receipt has TEST_FAILED for " + failed + ", but the reports are red for " + classes(red);
    }

    private static Map<String, Object> inventory(Workspace workspace) throws IOException {
        Map<String, Object> coverage = CanonicalJson.readFile(workspace.projectFile(".test-gate/baseline/coverage.json"));
        return CanonicalJson.object(coverage.get("inventory"), "inventory");
    }

    private static int baselineTests(Workspace workspace) throws IOException {
        return inventory(workspace).values().stream()
                .mapToInt(tests -> CanonicalJson.object(tests, "inventory").size()).sum();
    }

    /**
     * Read independently of the engine, so that the proof does not depend on the code that it checks. Gradle gives each
     * test task of the project a directory with its name.
     */
    static Reports reports(Workspace workspace) throws IOException {
        Reports result = new Reports(new TreeSet<>(), new TreeSet<>());
        Path directory = workspace.projectFile("build/test-results");
        if (!Files.exists(directory)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".xml")).toList()) {
                Matcher matcher = SUITE.matcher(Files.readString(file));
                if (!matcher.find()) {
                    // Left out, the class would be neither red nor missing.
                    throw new IllegalStateException("Not a report of a test class: " + file);
                }
                String name = matcher.group(1);
                int nested = name.indexOf('$');
                name = nested < 0 ? name : name.substring(0, nested);
                String id = id(workspace.task(directory.relativize(file).getName(0).toString()), name);
                result.all().add(id);
                if (!(matcher.group(2).equals("0") && matcher.group(3).equals("0"))) {
                    result.red().add(id);
                }
            }
        }
        return result;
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
