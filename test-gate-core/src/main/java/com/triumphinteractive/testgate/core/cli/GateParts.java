package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.Assignment;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.receipt.GatePart;
import com.triumphinteractive.testgate.core.receipt.GatePlan;
import com.triumphinteractive.testgate.core.receipt.RunVerifier;
import com.triumphinteractive.testgate.core.receipt.Seal;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The tries of a gate run in parts: whether they are complete and belong to the plan, and which of them count. What the
 * results mean is the business of {@link RunVerifier}, as for a run in one build.
 */
final class GateParts {

    private final GatePlan plan;
    /** File name to the finished tries of this plan, in the order of the names. */
    private final SortedMap<String, GatePart> finished = new TreeMap<>();
    private final SortedMap<String, GatePart> unfinished = new TreeMap<>();
    private final List<String> problems;
    /** The try of each part whose results count. */
    private final List<GatePart> counted = new ArrayList<>();
    private final List<String> notices = new ArrayList<>();

    private GateParts(GatePlan plan, List<String> problems) {
        this.plan = plan;
        this.problems = new ArrayList<>(problems);
    }

    /**
     * Reads every try. One that cannot be used is a problem and hides no other one: what a good one found out about the
     * selection counts either way.
     */
    static GateParts read(RunDirectory directory, Seal seal, GatePlan plan, String planSha256) throws IOException {
        RunDirectory.Content content = directory.content();
        GateParts parts = new GateParts(plan, content.problems());
        SortedMap<String, SortedSet<String>> earlier = new TreeMap<>();
        for (String name : content.parts()) {
            try {
                Map<String, Object> json = directory.read(name).json();
                Optional<Seal.Problem> problem = seal.check(json);
                if (problem.isPresent()) {
                    parts.wrong(name, problem.get().message());
                    continue;
                }
                GatePart part = GatePart.parse(json);
                if (!name.equals(GatePart.fileName(part.attemptId()))) {
                    parts.wrong(name, "it is a copy of " + GatePart.fileName(part.attemptId()));
                    continue;
                }
                List<String> foreign = part.problems(plan, planSha256);
                foreign.forEach(what -> parts.wrong(name, what));
                if (foreign.isEmpty()) {
                    (part.finished() ? parts.finished : parts.unfinished).put(name, part);
                    earlier.put(name, part.earlier());
                }
            } catch (IOException | JsonException e) {
                parts.wrong(name, "it cannot be read: " + e.getMessage());
            }
        }
        earlier.forEach((name, before) -> before.stream().filter(other -> !content.parts().contains(other))
                .forEach(other -> parts.problems.add(other + " is missing. It was there when " + name + " started. "
                        + "Copy the files of all tries, also of those that failed.")));
        return parts;
    }

    private void wrong(String name, String what) {
        problems.add(name + " cannot be used: " + what + ".");
    }

    /**
     * Whether everything is there that had to run, and nothing is open.
     *
     * @param given          ids of the tries that the user says broke off
     * @param withCandidates test tasks that look at any class file
     */
    List<String> check(SortedSet<String> given, SortedSet<String> withCandidates) {
        SortedSet<String> open = new TreeSet<>();
        unfinished.values().forEach(part -> open.add(part.attemptId()));
        open.stream().filter(id -> !given.contains(id)).forEach(id -> problems.add(GatePart.fileName(id) + " is not "
                + "finished. Its build may still run, or the file was copied too early: wait, and copy it again. If "
                + "the build broke off, say so with -PtestGateUnfinished=" + id + ", and repeat the part."));
        given.stream().filter(id -> !open.contains(id)).forEach(id -> problems.add("-PtestGateUnfinished names " + id
                + ", which is no unfinished try of this run."));
        SortedMap<String, Assignment> assignments = new TreeMap<>();
        tries().forEach((tests, tries) -> assignments.put(tries.getFirst().attemptId(), tests));
        if (assignments.isEmpty()) {
            problems.add("No part has finished.");
        }
        plan.tests().forEach((task, tests) -> problems.addAll(Parts.assignmentProblems(task, tests,
                needsWholeTask(task, withCandidates), assignments)));
        return List.copyOf(problems);
    }

    private boolean needsWholeTask(String task, SortedSet<String> withCandidates) {
        return plan.full() && withCandidates.contains(task);
    }

    /**
     * The test tasks of which some part had to run something. Not one whose patterns leave out all of its selected
     * classes, but one without a known test: only a task that finished shows that it has none.
     */
    SortedSet<String> tasksToFinish(SortedSet<String> withCandidates) {
        SortedSet<String> tasks = new TreeSet<>();
        plan.tests().forEach((task, tests) -> {
            if (!tests.isEmpty() || needsWholeTask(task, withCandidates)) {
                tasks.add(task);
            }
        });
        return tasks;
    }

    /** Finished tries with the same assignment are tries of one part. */
    private Map<Assignment, List<GatePart>> tries() {
        Map<Assignment, List<GatePart>> tries = new LinkedHashMap<>();
        finished.values().forEach(part -> tries.computeIfAbsent(part.tests(), key -> new ArrayList<>()).add(part));
        return tries;
    }

    /** What the selector missed in any finished try, whatever a repeat of it did. */
    SortedMap<String, SortedSet<String>> missedFailures(Set<String> infrastructureFailures) {
        SortedMap<String, SortedSet<String>> missed = new TreeMap<>();
        finished.values().forEach(part -> RunVerifier.missedFailures(plan.plan().selection(), infrastructureFailures,
                part.result().results(), part.result().executed())
                .forEach((task, tests) -> missed.computeIfAbsent(task, key -> new TreeSet<>()).addAll(tests)));
        return missed;
    }

    /** Test task to its classes that failed in any finished try. */
    SortedMap<String, SortedSet<String>> failed() {
        SortedMap<String, SortedSet<String>> failed = new TreeMap<>();
        finished.values().forEach(part -> part.result().failed()
                .forEach((task, tests) -> failed.computeIfAbsent(task, key -> new TreeSet<>()).addAll(tests)));
        return failed;
    }

    /**
     * Takes one try of each part. A failure counts until a try without any failure ran at least the tests of the class
     * that failed: a repeat that skipped them says nothing. Of several such tries the one with the most finished
     * tasks counts, and then the one with the most tests.
     */
    void choose() {
        for (List<GatePart> tries : tries().values()) {
            Optional<GatePart> green = tries.stream().filter(part -> part.result().failed().isEmpty())
                    .filter(part -> tries.stream().allMatch(other -> notRepeated(other, part).isEmpty()))
                    .max(Comparator.comparingInt((GatePart part) -> part.result().executed().size())
                            .thenComparingInt(part -> part.result().executions())
                            .thenComparing(Comparator.comparing(GatePart::attemptId).reversed()));
            GatePart chosen = green.orElseGet(() -> tries.stream()
                    .filter(part -> !part.result().failed().isEmpty()).findFirst().orElseThrow());
            counted.add(chosen);
            for (GatePart other : tries) {
                if (green.isPresent()) {
                    other.result().failed().forEach((task, tests) -> notices.add(String.join(", ", tests) + " of "
                            + task + " failed in " + other.attemptId() + " and passed in " + chosen.attemptId() + "."));
                } else if (other.result().failed().isEmpty()) {
                    tries.forEach(red -> notRepeated(red, other).forEach(what -> notices.add(other.attemptId()
                            + " has no failure and does not make up for " + red.attemptId() + ": " + what + ".")));
                }
            }
        }
        unfinished.keySet().forEach(name -> notices.add(name + " did not finish, and nobody knows whether a test "
                + "failed in it."));
    }

    /** What failed in one try and did not run as often in another one. */
    private static List<String> notRepeated(GatePart red, GatePart green) {
        List<String> missing = new ArrayList<>();
        red.result().failed().forEach((task, tests) -> tests.forEach(test -> {
            TestCounts before = red.result().results().get(task).get(test);
            TestCounts now = green.result().results().getOrDefault(task, new TreeMap<>()).get(test);
            if (before.methods().isEmpty()
                    || red.result().failedOutsideTests().getOrDefault(task, new TreeSet<>()).contains(test)) {
                missing.add(test + " of " + task + " failed outside of its tests, so no repeat can show that it works");
                return;
            }
            before.methods().forEach((type, methods) -> methods.forEach((method, times) -> {
                int again = now == null ? 0 : now.methods().getOrDefault(type, new TreeMap<>()).getOrDefault(method, 0);
                if (again < times) {
                    missing.add(type + " ran '" + method + "' " + times + " times in " + task + ", and " + again
                            + " times in the repeat");
                }
            }));
        }));
        return missing;
    }

    /**
     * The tasks that every part finished that has something of it, with the id of the plan, as the execution markers of
     * a run in one build have it.
     */
    SortedMap<String, String> executions() {
        SortedMap<String, String> executions = new TreeMap<>();
        for (String task : plan.testTasks().keySet()) {
            List<GatePart> having = counted.stream().filter(part -> part.tests().has(task)).toList();
            if (!having.isEmpty() && having.stream().allMatch(part -> part.result().executed().contains(task))) {
                executions.put(task, plan.recordingId());
            }
        }
        return executions;
    }

    SortedMap<String, SortedMap<String, TestCounts>> results() {
        SortedMap<String, SortedMap<String, TestCounts>> results = new TreeMap<>();
        counted.forEach(part -> part.result().results().forEach((task, tests) -> {
            if (!tests.isEmpty()) {
                results.computeIfAbsent(task, key -> new TreeMap<>()).putAll(tests);
            }
        }));
        return results;
    }

    List<String> notices() {
        return notices;
    }

    int size() {
        return counted.size();
    }

    /** Every try, for the receipt. */
    List<Map<String, Object>> describe() {
        SortedMap<String, GatePart> all = new TreeMap<>(finished);
        all.putAll(unfinished);
        List<Map<String, Object>> tries = new ArrayList<>();
        all.values().forEach(part -> {
            Map<String, Object> json = new TreeMap<>();
            json.put("attemptId", part.attemptId());
            json.put("state", part.state());
            json.put("counted", counted.contains(part));
            json.put("tests", part.tests().toJson());
            json.put("failed", part.finished() ? part.result().failed() : Map.of());
            tries.add(json);
        });
        return tries;
    }
}
