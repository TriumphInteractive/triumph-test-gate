package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.util.Set;
import java.util.SortedMap;

/**
 * What {@link RunVerifier} compares.
 *
 * @param project                repository-relative directory of the project that ran, empty for the root directory
 * @param tree                   working tree after the run, compared with the same commit as in the plan
 * @param sourceFilesSha256      one digest of the files of the source directories now, as in the plan
 * @param localFiles             those of them that the checked-out commit does not contain, as in the plan
 * @param seal                   how the engine seals what it writes now, as in the plan
 * @param headGraphSha256        digest of the head graph file now
 * @param base                   baseline graph if it still matches the digest in the plan
 * @param baseline               {@code null} if the plan names no baseline, or if it is another one by now
 * @param baselineSha256         digest of the coverage file now, {@code null} if the plan names no baseline
 * @param executions             test task to the plan id in its execution marker; no entry without a marker
 * @param reports                test task to its results; no entry without results
 * @param infrastructureFailures test classes whose failures do not trip the kill-switch
 */
public record RunInput(
        SelectionDocument plan,
        String project,
        WorkingTree tree,
        String sourceFilesSha256,
        SortedMap<String, String> localFiles,
        String seal,
        DependencyGraph head,
        String headGraphSha256,
        DependencyGraph base,
        CoverageBaseline baseline,
        String baselineSha256,
        SortedMap<String, String> toolchain,
        SortedMap<String, String> executions,
        SortedMap<String, SortedMap<String, TestCounts>> reports,
        Set<String> infrastructureFailures,
        boolean killSwitchActive) {
}
