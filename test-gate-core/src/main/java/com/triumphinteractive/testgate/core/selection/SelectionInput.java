package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestTaskSetup;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.List;
import java.util.SortedMap;

/**
 * Everything that {@link ImpactSelector} looks at.
 *
 * @param baseline         {@code null} if there is no baseline that can be read; {@code baselineProblems} then
 *                         says why
 * @param base             graph of the baseline commit, {@code null} together with {@code baseline}
 * @param baselineProblems escalations that were found while the baseline was loaded
 * @param testTasks        test task path to its setup now
 * @param baseCommit       commit that {@code tree} was compared with. With {@code null} the baseline may not narrow
 *                         the run, and says only which tests there are
 * @param weakenedTests    changed test source to the reason why the edit is not append-only
 * @param appendOnlyEnforced whether {@code weakenedTests} names every edit that can remove a test. Without the check,
 *                         any changed source can
 * @param killSwitch       why the kill-switch is active, or {@code null}
 * @param libraries        what the annotation types of the libraries are composed of
 */
public record SelectionInput(
        CoverageBaseline baseline,
        DependencyGraph base,
        DependencyGraph head,
        List<Reason> baselineProblems,
        SortedMap<String, TestTaskSetup> testTasks,
        String baseCommit,
        WorkingTree tree,
        SortedMap<String, String> weakenedTests,
        boolean appendOnlyEnforced,
        SelectionPolicy policy,
        String killSwitch,
        boolean forceFull,
        boolean shadow,
        LibraryAnnotations libraries) {

    /**
     * For the tests of the adapters, which the engine cannot change: without libraries and with the append-only check.
     *
     * @param sourceDirs not used. Whether a file is a source comes from the inventories of the tree and the baseline
     */
    public SelectionInput(
            CoverageBaseline baseline,
            DependencyGraph base,
            DependencyGraph head,
            List<Reason> baselineProblems,
            SortedMap<String, TestTaskSetup> testTasks,
            String baseCommit,
            WorkingTree tree,
            SortedMap<String, String> weakenedTests,
            List<String> sourceDirs,
            SelectionPolicy policy,
            String killSwitch,
            boolean forceFull,
            boolean shadow) {
        this(baseline, base, head, baselineProblems, testTasks, baseCommit, tree, weakenedTests, true, policy,
                killSwitch, forceFull, shadow, LibraryAnnotations.none());
    }
}
