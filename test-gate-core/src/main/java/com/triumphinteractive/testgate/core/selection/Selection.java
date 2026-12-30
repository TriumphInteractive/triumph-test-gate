package com.triumphinteractive.testgate.core.selection;

import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Outcome of planning.
 *
 * @param decision        what the gate does
 * @param naturalDecision what the selector alone would do, without shadow mode, a forced full run, or a kill-switch.
 *                        The shadow check applies if this is {@code SCOPED} while everything runs
 * @param baseCommit      baseline commit that the diff starts from, or {@code null}
 * @param headCommit      checked-out commit
 * @param dirty           the working tree has uncommitted changes
 * @param escalations     why the decision is {@code FULL}
 * @param selectedTests   test task path to selected test classes; all known tests for {@code FULL}
 * @param wouldSelect     test task path to what the selector chose, also for {@code FULL}
 * @param testReasons     test class to the reason for its selection
 * @param mayNotRun       test task path to classes that had no tests in the baseline and may still have none: they are
 *                        selected if affected, but {@code verify} does not expect them
 * @param ignoredChanges  the changed files that are no escalation only because {@code policy.ignored} names them, or
 *                        because they belong to no project that a gated test task uses
 */
public record Selection(
        Decision decision,
        Decision naturalDecision,
        String baseCommit,
        String headCommit,
        boolean dirty,
        List<String> changedFiles,
        List<Reason> escalations,
        SortedMap<String, SortedSet<String>> selectedTests,
        SortedMap<String, SortedSet<String>> wouldSelect,
        SortedMap<String, Reason> testReasons,
        SortedMap<String, SortedSet<String>> mayNotRun,
        List<String> ignoredChanges) {

    public static final int SCHEMA_VERSION = 3;

    /** Whether the plan wants a result of the class in this task. */
    public boolean expects(String task, String test) {
        return selectedTests.containsKey(task) && selectedTests.get(task).contains(test)
                && !(mayNotRun.containsKey(task) && mayNotRun.get(task).contains(test));
    }
}
