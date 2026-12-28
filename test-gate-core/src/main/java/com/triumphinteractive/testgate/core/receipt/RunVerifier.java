package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Compares what ran with what was planned. A pure function: it reads no files. */
public final class RunVerifier {

    /**
     * @param problems       why the run does not pass; empty if it passes
     * @param missedFailures test task to failed classes that the selector would not have chosen
     * @param notices        what the check cannot rule out; for humans
     */
    public record Result(List<Reason> problems, SortedMap<String, SortedSet<String>> missedFailures,
            List<String> notices) {

        public boolean passed() {
            return problems.isEmpty();
        }
    }

    private final RunInput input;
    private final Selection selection;
    /** Test task to the results of this run, each for the test class that ran it. */
    private final SortedMap<String, SortedMap<String, TestCounts>> reports;
    /** The comparison with what the baseline ran. */
    private final BaselineAccount account;
    private final List<Reason> problems = new ArrayList<>();
    private final SortedSet<String> notices = new TreeSet<>();

    private RunVerifier(RunInput input) {
        this.input = input;
        this.selection = input.plan().selection();
        this.reports = input.reports();
        this.account = new BaselineAccount(input);
    }

    public static Result verify(RunInput input) {
        SortedSet<String> tasks = new TreeSet<>();
        input.plan().selection().selectedTests().forEach((task, tests) -> {
            if (!tests.isEmpty()) {
                tasks.add(task);
            }
        });
        return new RunVerifier(input).run(null, tasks);
    }

    /**
     * For a run in parts, of which a part can have several tries.
     *
     * @param missed what the selector missed in any try, and not only in the results of the input
     * @param tasks  the test tasks of which a part had to run something, so that they must have finished
     */
    public static Result verify(RunInput input, SortedMap<String, SortedSet<String>> missed,
            SortedSet<String> tasks) {
        return new RunVerifier(input).run(missed, tasks);
    }

    private Result run(SortedMap<String, SortedSet<String>> missedInParts, SortedSet<String> tasksToFinish) {
        boolean sameSources = checkInputs();
        checkMarkers(tasksToFinish);
        checkExecution();
        reports.forEach((task, tests) -> tests.forEach((test, counts) -> {
            if (counts.failed() > 0) {
                problem("TEST_FAILED", test, test + " failed in " + task + ".");
            }
        }));
        account.compare();
        problems.addAll(account.problems());
        notices.addAll(account.notices());
        SortedMap<String, SortedSet<String>> missed = missedInParts != null ? missedInParts
                : sameSources ? missedFailures(selection, input.infrastructureFailures(), reports, finishedTasks())
                : new TreeMap<>();
        missed.forEach((task, tests) -> tests.forEach(test -> problem("MISSED_FAILURE", test, test + " failed in "
                + task + ", but the selector would not have chosen it.")));
        return new Result(List.copyOf(problems), missed, List.copyOf(notices));
    }

    private boolean checkInputs() {
        if (!input.project().equals(input.plan().project())) {
            problem("WRONG_PROJECT", "", "The tests were selected for "
                    + SelectionDocument.describeProject(input.plan().project()) + ", and this run is for "
                    + SelectionDocument.describeProject(input.project()) + ".");
        }
        if (!input.tree().headCommit().equals(selection.headCommit())) {
            problem("HEAD_CHANGED", input.tree().headCommit(), "HEAD was " + selection.headCommit()
                    + " when the tests were selected.");
        }
        // What Git reports covers the whole repository, and the bytes of the source directories cover what Git calls
        // equal or does not look at.
        SortedSet<String> changed = differences(input.plan().fileDigests(), input.tree().digests());
        boolean sameSeal = input.seal().equals(input.plan().seal());
        if (!sameSeal) {
            boolean then = hasKey(input.plan().seal());
            problem("SEAL_CHANGED", "", "The tests were selected with " + (then ? "a" : "no") + " seal key, and this "
                    + "run has " + (!hasKey(input.seal()) ? "none" : then ? "another one" : "one")
                    + ". Both need the same value of " + Seal.KEY_VARIABLE + ".");
        } else if (!input.sourceFilesSha256().equals(input.plan().sourceFilesSha256())) {
            // The digests of the files depend on the key, so they are compared only with the same seal.
            SortedSet<String> local = differences(input.plan().localFiles(), input.localFiles());
            changed.addAll(local);
            if (changed.isEmpty()) {
                problem("WORKING_TREE_CHANGED", "", "The files of the source directories are not the ones that the "
                        + "tests were selected with. Git reports no difference, and the commit contains them, so a "
                        + "file changed in a way that Git calls equal, such as its line endings, or the source "
                        + "directories are other ones.");
            }
        }
        changed.forEach(path -> problem("WORKING_TREE_CHANGED", NodeIds.fileNode(path), path
                + " changed after the tests were selected."));
        if (!input.headGraphSha256().equals(input.plan().headGraphSha256())) {
            problem("HEAD_GRAPH_CHANGED", "", "The graph is not the one that the tests were selected with.");
        }
        boolean sameSources = problems.isEmpty();
        if (!Objects.equals(input.baselineSha256(), input.plan().baselineCoverageSha256())
                || input.plan().baselineGraphSha256() != null && input.base() == null) {
            problem("BASELINE_CHANGED", "", "The baseline is not the one that the tests were selected with.");
        }
        if (!input.toolchain().equals(input.plan().toolchain())) {
            problem("TOOLCHAIN_CHANGED", "", "The toolchain is not the one that the tests were selected with.");
        }
        if (input.killSwitchActive() && selection.decision() == Decision.SCOPED) {
            problem("KILLSWITCH_ACTIVE", "", "The kill-switch was tripped after the tests were selected.");
        }
        return sameSources;
    }

    /** @param policy as {@link Seal#policy} names a seal */
    private static boolean hasKey(String policy) {
        return policy.contains(" ");
    }

    /** Paths that one of the maps lacks or has with another digest. A deleted file has the digest {@code null}. */
    private static SortedSet<String> differences(SortedMap<String, String> before, SortedMap<String, String> now) {
        SortedSet<String> paths = new TreeSet<>(before.keySet());
        paths.addAll(now.keySet());
        paths.removeIf(path -> before.containsKey(path) == now.containsKey(path)
                && Objects.equals(before.get(path), now.get(path)));
        return paths;
    }

    private void checkMarkers(SortedSet<String> tasksToFinish) {
        tasksToFinish.forEach(task -> {
            if (!input.executions().containsKey(task)) {
                problem("TASK_NOT_EXECUTED", task, task + " did not run, or did not finish.");
            }
        });
        input.executions().forEach((task, planId) -> {
            if (!planId.equals(input.plan().planId())) {
                problem("STALE_EXECUTION", task, "The results of " + task + " belong to another plan.");
            }
        });
    }

    private void checkExecution() {
        selection.selectedTests().forEach((task, tests) -> {
            for (String test : tests) {
                if (!executed(task, test) && !excludedFrom(task, test) && selection.expects(task, test)) {
                    if (provenEmpty(task, test)) {
                        notices.add(test + " was selected for " + task + ", which found no test in it. The graph "
                                + "cannot tell whether it is a test, because it depends on a library.");
                    } else {
                        String why = account.missingResult(task, test);
                        if (why != null) {
                            problem("TEST_NOT_EXECUTED", test, test + " was selected for " + task
                                    + " but did not run." + why);
                        }
                    }
                }
            }
        });
        reports.forEach((task, tests) -> {
            SortedSet<String> selected = selection.selectedTests().get(task);
            if (selected == null) {
                problem("UNSELECTED_TEST_EXECUTED", task, "The plan does not know the test task " + task + ".");
            } else if (selection.decision() == Decision.SCOPED) {
                for (String test : tests.keySet()) {
                    if (!selected.contains(test)) {
                        problem("UNSELECTED_TEST_EXECUTED", test, test + " ran in " + task + " but was not selected.");
                    }
                }
            }
        });
    }

    /**
     * Two test tasks can share their classes and split them by tag. A class that this task did not run in the baseline
     * either only has to run in some other task.
     */
    private boolean excludedFrom(String task, String test) {
        return !account.knows(task, test) && selection.selectedTests().entrySet().stream()
                .anyMatch(other -> !other.getKey().equals(task) && other.getValue().contains(test)
                        && executed(other.getKey(), test));
    }

    /**
     * An undecided class without a report has no test if the task ran it for this plan: the marker says so. That is
     * no explanation for a class that had tests in the baseline.
     */
    private boolean provenEmpty(String task, String test) {
        boolean reported = reports.getOrDefault(task, new TreeMap<>()).containsKey(test);
        return input.head().undecidedTests().contains(test) && !account.knows(test) && !reported
                && input.plan().planId().equals(input.executions().get(task));
    }

    private boolean executed(String task, String test) {
        SortedMap<String, TestCounts> ofTask = reports.get(task);
        return ofTask != null && ofTask.containsKey(test) && ofTask.get(test).tests() > 0;
    }

    /** The tasks with the execution marker of this plan. */
    private SortedSet<String> finishedTasks() {
        SortedSet<String> tasks = new TreeSet<>(input.executions().keySet());
        tasks.removeIf(task -> !input.plan().planId().equals(input.executions().get(task)));
        return tasks;
    }

    /**
     * The failures that show that the selector would have left out a test that it needed.
     *
     * @param infrastructureFailures test classes whose failures say nothing about the selection
     * @param finished               test tasks whose results belong to the plan
     * @return test task to test classes
     */
    public static SortedMap<String, SortedSet<String>> missedFailures(Selection selection,
            Set<String> infrastructureFailures, SortedMap<String, SortedMap<String, TestCounts>> reports,
            Set<String> finished) {
        SortedMap<String, SortedSet<String>> missed = new TreeMap<>();
        if (selection.naturalDecision() != Decision.SCOPED || selection.decision() != Decision.FULL) {
            return missed;
        }
        reports.forEach((task, tests) -> {
            SortedSet<String> failed = new TreeSet<>();
            tests.forEach((test, counts) -> {
                if (counts.failed() > 0) {
                    failed.add(test);
                }
            });
            failed.removeAll(selection.wouldSelect().getOrDefault(task, new TreeSet<>()));
            failed.removeAll(infrastructureFailures);
            if (!failed.isEmpty() && finished.contains(task)) {
                missed.put(task, failed);
            }
        });
        return missed;
    }

    private void problem(String code, String subject, String message) {
        problems.add(new Reason(code, subject, message, List.of()));
    }
}
