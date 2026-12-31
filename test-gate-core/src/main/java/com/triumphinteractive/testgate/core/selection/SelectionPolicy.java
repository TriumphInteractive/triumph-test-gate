package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.policy.PolicyRule;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.function.Predicate;

/**
 * Policy of one plan.
 *
 * @param rules                  active escalation rules
 * @param ignored                globs of the user; files that match need no model in the graph
 * @param escalateOnBootSetTouch full run if a shared context boot is affected; otherwise all context tests are selected
 * @param bodyChanges            what selects tests for a class of which only method bodies changed
 * @param canaries               tests that are always selected
 * @param sourceReadingTests     test class to globs of the files that it reads
 * @param gateFiles              baseline and kill-switch, which are validated on their own and never count as changes
 * @param unrelated              source files of projects of the build that no gated test task uses. They need no model,
 *                               unless they are deleted
 * @param notFollowed            changes in the sources of other projects of which the graph does not know everything that
 *                               they reach: the build does more than compile the file, or it may have done so before
 *                               the file was deleted
 */
public record SelectionPolicy(
        List<PolicyRule> rules,
        List<String> ignored,
        boolean escalateOnBootSetTouch,
        BodyChanges bodyChanges,
        SortedSet<String> canaries,
        SortedMap<String, List<String>> sourceReadingTests,
        Predicate<String> gateFiles,
        Predicate<String> unrelated,
        Predicate<ChangedFile> notFollowed) {
}
