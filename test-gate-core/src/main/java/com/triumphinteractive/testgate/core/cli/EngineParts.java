package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.receipt.TestReports;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.SortedMap;

/** The parts of the engine that the command line connects: coverage, reports, and test source verification. */
interface EngineParts {

    CoverageBaseline readCoverage(Path file) throws IOException;

    void writeCoverage(Path file, CoverageBaseline coverage) throws IOException;

    /** @throws GateFailedException if the recording is incomplete or uncertain */
    CoverageBaseline mergeCoverage(DependencyGraph head, Path shards, SortedMap<String, Path> junitXml,
            SortedMap<String, String> toolchain) throws IOException;

    TestReports readReports(Path junitXmlDir) throws IOException;

    Optional<TestSourceVerifier> verifier(String path);
}
