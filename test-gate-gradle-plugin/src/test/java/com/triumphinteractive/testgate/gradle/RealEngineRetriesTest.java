package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Flaky tests that the test retry plugin repeats, with the published plugin, the real engine, and the real recorder.
 * A test fails once if the file {@code build/flaky} exists, and deletes it.
 */
class RealEngineRetriesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String FLAKY = "build/flaky";
    private static final String BASELINE = ".test-gate/baseline/coverage.json";

    @TempDir
    Path directory;

    private TestProject project(String annotations, String parameter, String condition) throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "id 'org.gradle.test-retry' version '1.6.6'", """
                test {
                    useJUnitPlatform()
                    retry { maxRetries = 1 }
                }
                """);
        project.write(RealEngineResultsTest.WORD_TEST, """
                package demo;
                class WordTest {
                    %s
                    void says(%s) {
                        if (%snew java.io.File("%s").delete()) {
                            throw new AssertionError("flaky");
                        }
                        org.junit.jupiter.api.Assertions.assertEquals(4, new Word().say().length());
                    }
                }
                """.formatted(annotations, parameter, condition, FLAKY));
        RealEngineClassPathTest.commit(directory);
        return project;
    }

    private static Object recorded(TestProject project, String test) {
        Map<?, ?> inventory = (Map<?, ?>) project.json(BASELINE).get("inventory");
        return ((Map<?, ?>) ((Map<?, ?>) inventory.get(":test")).get(test)).get("methods");
    }

    @Test
    void retriedTestCountsOnceInTheBaselineAndFailsAGateRun() throws Exception {
        TestProject project = project("@org.junit.jupiter.api.Test", "", "");
        project.write(FLAKY, "");
        project.run(MERGE, COLLECT);
        assertFalse(project.exists(FLAKY));
        assertEquals(Set.of("demo.CountTest | counts() 1/0/0", "demo.WordTest | says() 2/0/1"),
                TestLedger.rows(project, "", "test", false));
        assertEquals(Map.of("demo.WordTest", Map.of("says()", 1L)), recorded(project, "demo.WordTest"));

        // The next run has no failure and so one result less, and nothing is missing.
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.run(VERIFY);
        assertEquals(Map.of(":test", List.of("demo.WordTest")),
                project.json("build/test-gate/selection.json").get("selectedTests"));
        assertEquals(Set.of("demo.WordTest | says() 1/0/0"), TestLedger.rows(project, "", "test", false));
        assertTrue(project.passed());

        // The test passes in its second attempt, and the gate still refuses the run. A repeated build passes.
        project.write(FLAKY, "");
        BuildResult flaky = project.fail(VERIFY);
        assertEquals(Set.of("demo.WordTest | says() 2/0/1"), TestLedger.rows(project, "", "test", false));
        assertTrue(flaky.getOutput().contains("TEST_FAILED: demo.WordTest failed in :test."), flaky.getOutput());
        assertFalse(project.passed());
        project.run(VERIFY);
        assertTrue(project.passed());
    }

    /** The plugin repeats a method with all its invocations, also with those that passed. */
    @Test
    void recordingWithARepeatedSuccessIsRefused() throws Exception {
        TestProject project = project("@org.junit.jupiter.params.ParameterizedTest\n"
                + "@org.junit.jupiter.params.provider.ValueSource(ints = {1, 2})", "int number", "number == 2 && ");
        project.write(FLAKY, "");
        BuildResult refused = project.fail(MERGE, COLLECT);
        assertFalse(project.exists(FLAKY));
        assertTrue(refused.getOutput().contains(":test ran '[1] 1' of demo.WordTest 2 times, and a test of this class "
                + "failed before it passed."), refused.getOutput());
        assertTrue(refused.getOutput().contains("Record the baseline again."), refused.getOutput());
        assertFalse(project.exists(BASELINE));

        project.run(MERGE, COLLECT);
        assertEquals(Map.of("demo.WordTest", Map.of("[1] 1", 1L, "[2] 2", 1L)), recorded(project, "demo.WordTest"));
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.run(VERIFY);
        assertTrue(project.passed());
    }
}
