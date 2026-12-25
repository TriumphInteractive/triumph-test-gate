package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * With {@code reports.junitXml.mergeReruns = true} Gradle writes one test case for all runs of a test, and one that
 * fails and then passes is a test case that passed. The gate counts results, so it turns the option off for the
 * builds in which it is active, and for no other one. The runs come from the test retry plugin of Gradle.
 */
class MergedRerunsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String REPORT = "/TEST-demo.FlakyTest.xml";
    private static final String PUBLIC = "build/test-results/test" + REPORT;
    private static final String COPY = "build/test-gate/reports/test" + REPORT;
    private static final Set<String> ROWS = Set.of("demo.AlphaTest | works() 1/0/0", "demo.BetaTest | works() 1/0/0",
            "demo.FlakyTest | works() 2/0/1");

    @TempDir
    Path directory;
    private TestProject project;

    /** The test fails when it runs for the first time in a build, and passes when it runs again. */
    @BeforeEach
    void retries() {
        project = TestProject.java(directory, """
                test {
                    retry { maxRetries = 1 }
                    reports.junitXml.mergeReruns = true
                    systemProperty 'attempt', file('build/attempt').path
                    doFirst { new File(systemProperties.attempt).delete() }
                }
                """);
        project.write("build.gradle", project.read("build.gradle").replaceFirst("plugins \\{",
                "plugins {\nid 'org.gradle.test-retry' version '1.6.6'"));
        project.test("test", "FlakyTest", "if (new java.io.File(System.getProperty(\"attempt\")).createNewFile()) { "
                + "throw new AssertionError(\"first attempt\"); }");
    }

    /** The test cases of a report, each with what it has inside. */
    private List<String> cases(String report) {
        String xml = project.read(report);
        return Pattern.compile("<testcase [^>]*?(/>|>\\s*<(\\w+)|></testcase>)").matcher(xml).results()
                .map(match -> match.group(2) == null ? "passed" : match.group(2)).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", ""})
    void everyRunIsATestCaseWhileTheGateIsActive(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        if (!version.isEmpty()) {
            project.gradleVersion(version);
        }
        project.run("test");
        assertEquals(List.of("flakyFailure"), cases(PUBLIC));
        assertFalse(project.exists("build/test-gate"));

        // The stub engine wants reports without a failure, so it refuses the gate run and accepts the recording.
        for (int run = 0; run < 2; run++) {
            BuildResult gate = project.fail(VERIFY);
            assertTrue(gate.getOutput().contains("failed: demo.FlakyTest"), gate.getOutput());
            assertEquals(run == 1, gate.getOutput().contains("Reusing configuration cache."), gate.getOutput());
            assertEquals(List.of("failure", "passed"), cases(COPY));
            assertEquals(List.of("failure", "passed"), cases(PUBLIC));
            assertEquals(ROWS, TestLedger.rows(project, "", "test", version.equals("9.0.0")));
        }
        project.runTwice(MERGE, COLLECT);
        assertEquals(ROWS, TestLedger.rows(project, "", "test", version.equals("9.0.0")));
        assertEquals(List.of("failure", "passed"), cases(COPY));

        // A plain build has the report that the user configured, before and after.
        project.run("test", "--rerun");
        assertEquals(List.of("flakyFailure"), cases(PUBLIC));
    }

    /** An action of the task cannot change the option any more: Gradle has fixed its value by then. */
    @Test
    void aLaterHookThatTurnsTheOptionOnAgainIsRefused() {
        project.append("build.gradle", "gradle.taskGraph.whenReady { test.reports.junitXml.mergeReruns = true }\n");
        for (List<String> build : List.of(List.of(VERIFY), List.of(MERGE, COLLECT))) {
            BuildResult result = project.fail(build.toArray(String[]::new));
            assertTrue(result.getOutput().contains("The test gate needs every result in the JUnit XML report of :test"),
                    result.getOutput());
            assertFalse(project.exists(COPY));
            assertFalse(project.exists("build/test-gate/executions/test.txt"));
            assertFalse(project.exists("build/attempt"), "no test ran");
        }
        project.run("test");
        assertEquals(List.of("flakyFailure"), cases(PUBLIC));
    }
}
