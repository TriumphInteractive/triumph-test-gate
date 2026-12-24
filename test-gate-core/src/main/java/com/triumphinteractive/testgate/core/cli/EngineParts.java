package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.receipt.TestReports;
import com.triumphinteractive.testgate.core.selection.GraphData;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.SortedMap;

/** The parts of the engine that the command line connects: graph, coverage, reports, and test source verification. */
interface EngineParts {

    /** @param commitSha commit of the classes, or {@code null} for a dirty working tree */
    GraphData buildGraph(ProjectLayout layout, String commitSha) throws IOException;

    GraphData readGraph(Path file) throws IOException;

    void writeGraph(Path file, GraphData graph) throws IOException;

    CoverageBaseline readCoverage(Path file) throws IOException;

    void writeCoverage(Path file, CoverageBaseline coverage) throws IOException;

    /** @throws GateFailedException if the recording is incomplete or uncertain */
    CoverageBaseline mergeCoverage(GraphData head, Path shards, SortedMap<String, Path> junitXml,
            SortedMap<String, String> toolchain) throws IOException;

    TestReports readReports(Path junitXmlDir) throws IOException;

    Optional<TestSourceVerifier> verifier(String path);
}
