package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Each step of a run needs the step before it from the same build. What an earlier build left in the build directory
 * is no evidence, however complete it looks.
 */
class CurrentBuildTest {

    private static final String RECEIPT = "build/test-gate/receipt.json";
    private static final String BASELINE = ".test-gate/baseline/receipt.json";
    private static final String[] RECORD = {"testGateMergeCoverage", "-PtestGateCollect=true"};

    /** {@code -Pskip=<task>,<how>} takes one task of the gate out of the build, and the tests with it. */
    private static final String SKIP = """
            def skip = providers.gradleProperty('skip').orNull?.split(',')
            if (skip) {
                tasks.named(skip[0]) {
                    if (skip[1] == 'disabled') { enabled = false } else { onlyIf { false } }
                }
                test.enabled = false
            }
            """;

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "condition"})
    void aSkippedPlanCannotSealTheTestsOfAnEarlierBuild(String how) {
        TestProject project = TestProject.java(directory, SKIP);
        project.run("testGateVerify");
        assertTrue(project.passed());

        BuildResult result = project.fail("testGateVerify", "-Pskip=testGatePlan," + how);

        assertEquals(SKIPPED, result.task(":testGatePlan").getOutcome());
        assertTrue(result.getOutput().contains("testGateVerify needs the work of testGatePlan in this build, but "
                + "that task did not run"), result.getOutput());
        // The engine would find the plan and the results of the first build in order, and write a new receipt.
        assertFalse(project.exists(RECEIPT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "condition"})
    void aSkippedStartCannotMergeTheShardsOfAnEarlierRecording(String how) {
        TestProject project = TestProject.java(directory, SKIP);
        project.run(RECORD);
        project.write(BASELINE, "old");

        BuildResult result = project.fail("testGateMergeCoverage", "-PtestGateCollect=true",
                "-Pskip=testGatePrepareRecording," + how);

        assertEquals(SKIPPED, result.task(":testGatePrepareRecording").getOutcome());
        assertTrue(result.getOutput().contains("testGateMergeCoverage needs the work of testGatePrepareRecording in "
                + "this build, but that task did not run"), result.getOutput());
        assertEquals("old", project.read(BASELINE));
    }

    @ParameterizedTest
    @CsvSource({"testGateVerify,testGatePlan", "testGateMergeCoverage,testGatePrepareRecording"})
    void aSkippedGraphStopsTheRun(String task, String next) {
        TestProject project = TestProject.java(directory, SKIP);
        boolean recording = task.equals("testGateMergeCoverage");
        project.run(recording ? RECORD : new String[] {task});

        BuildResult result = project.fail(task, "-Pskip=testGateGraph,disabled",
                "-PtestGateCollect=" + recording);

        assertTrue(result.getOutput().contains(next + " needs the graph of this build, but testGateGraph did not "
                + "run"), result.getOutput());
        assertNull(result.task(":" + task));
        assertFalse(project.passed());
    }

    /**
     * The graph knows the test class, the plan or the recording does not, and after the tests it is back: without the
     * comparison, a baseline would have a test class that never ran.
     */
    @ParameterizedTest
    @ValueSource(strings = {"testGateVerify", "testGateMergeCoverage"})
    void graphAndRunMustDescribeTheSameTestClasses(String task) {
        TestProject project = TestProject.java(directory, """
                def target = layout.buildDirectory.file('classes/java/test/demo/BetaTest.class')
                def hidden = layout.buildDirectory.file('hidden/BetaTest.class')
                testGateGraph.doLast {
                    hidden.get().asFile.parentFile.mkdirs()
                    java.nio.file.Files.move(target.get().asFile.toPath(), hidden.get().asFile.toPath())
                }
                test.doLast {
                    java.nio.file.Files.move(hidden.get().asFile.toPath(), target.get().asFile.toPath())
                }
                """);
        boolean recording = task.equals("testGateMergeCoverage");

        BuildResult result = project.fail(task, "-PtestGateCollect=" + recording);

        assertTrue(result.getOutput().contains("The test classes changed after testGateGraph had read them: "
                + "demo/BetaTest.class is gone. " + (recording ? "testGatePrepareRecording" : "testGatePlan")),
                result.getOutput());
        assertNull(result.task(":test"));
        assertFalse(project.exists(recording ? BASELINE : RECEIPT));
    }

    /** The plan keeps its id and says that a test was never selected, before the tests or after them. */
    @ParameterizedTest
    @ValueSource(strings = {"testGatePlan", "test"})
    void thePlanMustNotChange(String after) {
        TestProject project = TestProject.java(directory, """
                def plan = layout.buildDirectory.file('test-gate/selection.json')
                %s.doLast {
                    def json = new groovy.json.JsonSlurper().parse(plan.get().asFile)
                    json.selectedTests[':test'] -= 'demo.BetaTest'
                    plan.get().asFile.text = groovy.json.JsonOutput.toJson(json)
                }
                """.formatted(after));
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.BetaTest")));

        BuildResult result = project.fail("testGateVerify");

        assertTrue(TestProject.failure(result).contains("selection.json changed while the build ran."),
                result.getOutput());
        assertFalse(project.exists(RECEIPT));
    }

    /**
     * The id in the file stays the same. A gate run reads the state for the last time when its tests have run, a
     * recording once more at its end.
     */
    @ParameterizedTest
    @CsvSource({"testGateVerify,testGatePlan", "testGateMergeCoverage,testGatePrepareRecording",
        "testGateMergeCoverage,test"})
    void theStateOfTheRunMustNotChange(String task, String after) {
        TestProject project = TestProject.java(directory, """
                def state = layout.buildDirectory.file('test-gate/run.json')
                %s.doLast {
                    def json = new groovy.json.JsonSlurper().parse(state.get().asFile)
                    json.candidates[':test'] -= 'demo/BetaTest.class'
                    state.get().asFile.text = groovy.json.JsonOutput.toJson(json)
                }
                """.formatted(after));
        boolean recording = task.equals("testGateMergeCoverage");

        BuildResult result = project.fail(task, "-PtestGateCollect=" + recording);

        assertTrue(TestProject.failure(result).contains("run.json changed while the build ran. The test gate wrote "
                + "there what this run goes by"), result.getOutput());
        assertEquals(after.equals("test") ? Set.of("demo.AlphaTest", "demo.BetaTest") : Set.of(),
                project.reports("test"));
        assertFalse(project.exists(recording ? BASELINE : RECEIPT));
    }

    @Test
    void aPreviewIsNoStartOfARun() {
        TestProject project = TestProject.java(directory, SKIP);
        project.run("testGateVerify");
        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        project.run("testGatePlan");

        BuildResult result = project.fail("testGateVerify", "-Pskip=testGatePlan,disabled");

        assertTrue(result.getOutput().contains("needs the work of testGatePlan in this build"), result.getOutput());
        assertFalse(project.exists(RECEIPT));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
    }
}
