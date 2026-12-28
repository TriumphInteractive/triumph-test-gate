package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.coverage.CoverageJson;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Document of type {@code GATE_PART}: one try of one part of a gate run. It is written before the first test and
 * replaced when all checks after the tests have passed, so a try that broke off in between leaves a trace.
 *
 * @param recordingId id of the plan
 * @param attemptId   new for each try. The file is called after it
 * @param planSha256  digest of the file with the plan
 * @param earlier     names of the files of other tries that were in the directory when this one started
 * @param result      {@code null} until the try has finished
 */
public record GatePart(String recordingId, String attemptId, String planSha256, Assignment tests,
        SortedSet<String> earlier, Result result) {

    public static final String TYPE = "GATE_PART";
    private static final int SCHEMA_VERSION = 1;
    private static final String STARTED = "STARTED";
    private static final String FINISHED = "FINISHED";

    /**
     * What the tests of a try did.
     *
     * @param executed           test tasks that left the execution marker of this try
     * @param results            test task to test class to its results
     * @param failedOutsideTests test task to classes with a failure that belongs to no test
     */
    public record Result(SortedSet<String> executed, SortedMap<String, SortedMap<String, TestCounts>> results,
            SortedMap<String, SortedSet<String>> failedOutsideTests) {

        /** Test task to its classes with a failure. */
        public SortedMap<String, SortedSet<String>> failed() {
            SortedMap<String, SortedSet<String>> failed = new TreeMap<>();
            results.forEach((task, tests) -> tests.forEach((test, counts) -> {
                if (counts.failed() > 0) {
                    failed.computeIfAbsent(task, key -> new TreeSet<>()).add(test);
                }
            }));
            return failed;
        }

        /** Invocations that ran, without the skipped ones. */
        public int executions() {
            return results.values().stream().flatMap(tests -> tests.values().stream())
                    .mapToInt(counts -> counts.tests() - counts.skipped()).sum();
        }
    }

    public boolean finished() {
        return result != null;
    }

    public String state() {
        return finished() ? FINISHED : STARTED;
    }

    public static String fileName(String attemptId) {
        return attemptId + ".json";
    }

    public GatePart finish(Result found) {
        return new GatePart(recordingId, attemptId, planSha256, tests, earlier, found);
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", SCHEMA_VERSION);
        json.put("type", TYPE);
        json.put("recordingId", recordingId);
        json.put("attemptId", attemptId);
        json.put("planSha256", planSha256);
        json.put("tests", tests.toJson());
        json.put("earlier", earlier);
        json.put("state", state());
        if (finished()) {
            json.put("executed", result.executed());
            json.put("results", CoverageJson.toJson(result.results()));
            json.put("failedOutsideTests", result.failedOutsideTests());
        }
        return json;
    }

    /** Reads the content. The caller checks the seal first. */
    public static GatePart parse(Map<String, Object> json) {
        StrictObject in = new StrictObject(json, "part");
        in.schemaVersion(SCHEMA_VERSION);
        String type = in.string("type");
        if (!type.equals(TYPE)) {
            throw new JsonException("It has the type " + type);
        }
        in.take("sealAlgorithm");
        in.take("seal");
        String state = in.string("state");
        if (!state.equals(STARTED) && !state.equals(FINISHED)) {
            throw new JsonException("Unknown state '" + state + "'");
        }
        GatePart part = new GatePart(in.string("recordingId"), in.string("attemptId"), in.string("planSha256"),
                Assignment.parse(in.take("tests"), "tests"), StrictObject.distinct(in.take("earlier"), "earlier"),
                state.equals(STARTED) ? null : new Result(StrictObject.distinct(in.take("executed"), "executed"),
                        CoverageJson.inventory(in.take("results"), "results"),
                        in.map("failedOutsideTests", StrictObject::distinct)));
        in.end();
        if (!PartReceipt.isAttempt(part.attemptId())) {
            throw new JsonException("Its attemptId " + part.attemptId() + " is not one of a part");
        }
        return part;
    }

    /** Why this is no try of a part of the plan. */
    public List<String> problems(GatePlan plan, String sha256OfPlan) {
        if (!recordingId.equals(plan.recordingId())) {
            return List.of("it belongs to the run " + recordingId + ", and the plan to " + plan.recordingId());
        }
        if (!planSha256.equals(sha256OfPlan)) {
            return List.of("it was made with another file of the plan");
        }
        List<String> problems = new ArrayList<>(tests.problems(plan.tests(), "The plan"));
        if (!plan.full() && !tests.whole().isEmpty()) {
            problems.add("it has all of " + String.join(", ", tests.whole()) + ", and the plan only selected classes");
        }
        if (finished()) {
            result.executed().stream().filter(task -> !tests.has(task))
                    .forEach(task -> problems.add("it ran " + task + ", of which it was given nothing"));
            result.results().forEach((task, classes) -> {
                if (!result.executed().contains(task)) {
                    problems.add("it has results of " + task + ", which did not finish there");
                }
                classes.keySet().stream().filter(test -> !tests.has(task, test)).forEach(test -> problems.add(
                        notGiven(task, test, plan)));
            });
        }
        return problems;
    }

    private static String notGiven(String task, String test, GatePlan plan) {
        boolean known = plan.tests().getOrDefault(task, new TreeSet<>()).contains(test);
        return "it has a result of " + test + " of " + task + ", which it was not given" + (!plan.full() || known ? ""
                : ". The plan does not know this class. Give all of " + task + " to one part (\"" + Assignment.ALL
                        + "\")");
    }
}
