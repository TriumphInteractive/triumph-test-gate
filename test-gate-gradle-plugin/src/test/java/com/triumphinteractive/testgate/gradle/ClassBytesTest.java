package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A class path names the class directories of the project without a digest: their content is the business of the
 * graph. So a class file there that is replaced under its name after the graph was made would be code that the plan
 * knows nothing about. Every step after the graph compares the bytes with those that the engine read.
 */
class ClassBytesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String[] RECORD = {"testGateMergeCoverage", "-PtestGateCollect=true"};
    private static final String RECEIPT = "build/test-gate/receipt.json";
    private static final String BASELINE = ".test-gate/baseline/receipt.json";
    private static final String CHANGED = "The compiled classes of the project changed after testGateGraph had read "
            + "them: demo/Calculator.class has other content. ";

    /** {@code -Pwhen} says at which moment the compiled class gets other bytes under its name. */
    private static final String REPLACE = """
            def compiled = layout.buildDirectory.file('classes/java/main/demo/Calculator.class')
            def when = providers.gradleProperty('when').orNull
            def replace = tasks.register('replace') {
                mustRunAfter when == 'plan' ? ['testGateGraph'] : ['testGatePlan', 'testGatePrepareRecording']
                doLast { compiled.get().asFile << 'x' }
            }
            if (when == 'plan') {
                testGatePlan.dependsOn replace
                testGatePrepareRecording.dependsOn replace
            } else if (when == 'task') {
                test.dependsOn replace
            } else if (when == 'action') {
                test.doFirst { compiled.get().asFile << 'x' }
            }
            """;

    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bytesThatAreReplacedBetweenTheGraphAndThePlanStopTheRun(boolean recording) {
        TestProject project = TestProject.java(directory, REPLACE);
        project.run(RECORD);
        project.plan(Map.of());
        project.run(VERIFY);
        assertTrue(project.passed());
        project.write(BASELINE, "old");

        BuildResult result = project.fail(recording ? "testGateMergeCoverage" : VERIFY, "-Pwhen=plan",
                "-PtestGateCollect=" + recording);

        assertTrue(TestProject.failure(result).contains(CHANGED
                + (recording ? "testGatePrepareRecording" : "testGatePlan") + " cannot go on"), result.getOutput());
        assertNull(result.task(":test"));
        // A recording leaves the receipt of a gate run alone.
        assertEquals(recording, project.exists(RECEIPT));
        assertEquals("old", project.read(BASELINE));
    }

    /** The plan gives the task nothing to do, and without the comparison the gate passes with code that no test ran. */
    @Test
    void bytesThatAreReplacedAfterThePlanStopATaskWithoutSelectedTests() {
        TestProject project = TestProject.java(directory, REPLACE);
        project.plan(Map.of());
        BuildResult same = project.runTwice(VERIFY);
        assertEquals(SKIPPED, same.task(":test").getOutcome());
        assertTrue(project.passed());

        BuildResult result = project.fail(VERIFY, "-Pwhen=task");

        assertEquals(FAILED, result.task(":test").getOutcome());
        assertTrue(TestProject.failure(result).contains("Execution failed for task ':test'"), result.getOutput());
        assertTrue(TestProject.failure(result).contains(CHANGED + ":test cannot go on"), result.getOutput());
        assertNull(result.task(":testGateVerify"));
        assertFalse(project.passed());
    }

    /** After Gradle asked the conditions of the task: the check directly before the tests finds it. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bytesThatAnActionOfTheTaskReplacesStopItBeforeItsTests(boolean recording) {
        TestProject project = TestProject.java(directory, REPLACE);

        BuildResult result = project.fail(recording ? "testGateMergeCoverage" : VERIFY, "-Pwhen=action",
                "-PtestGateCollect=" + recording);

        assertEquals(FAILED, result.task(":test").getOutcome());
        assertTrue(TestProject.failure(result).contains(CHANGED + ":test cannot go on"), result.getOutput());
        assertEquals(Set.of(), project.reports("test"));
        assertFalse(project.exists(recording ? BASELINE : RECEIPT));
    }

    /** A test may add a file to a class directory, but the code that was planned must still be there afterwards. */
    @Test
    void bytesThatATestReplacesFailItsTask() {
        TestProject project = TestProject.java(directory, "");
        project.test("test", "BetaTest", """
                java.nio.file.Path classes = java.nio.file.Path.of("build/classes/java/main/demo");
                java.nio.file.Files.writeString(classes.resolve("Added.class"), "new");
                java.nio.file.Files.writeString(classes.resolve("Calculator.class"), "x",
                        java.nio.file.StandardOpenOption.APPEND);
                """);

        BuildResult result = project.fail(VERIFY);

        assertEquals(FAILED, result.task(":test").getOutcome());
        assertTrue(TestProject.failure(result).contains(CHANGED + ":test cannot go on"), result.getOutput());
        assertFalse(result.getOutput().contains("Added.class"), result.getOutput());
        assertFalse(project.exists(RECEIPT));
    }

    /** Nothing has a reason to write there between the graph and the plan, so a new file counts as well. */
    @Test
    void aFileThatAppearsBetweenTheGraphAndThePlanStopsTheRunAndOneThatATestAddsDoesNot() {
        TestProject project = TestProject.java(directory, """
                def added = layout.buildDirectory.file('classes/java/main/demo/Added.class')
                if (providers.gradleProperty('add').present) {
                    testGateGraph.doLast { added.get().asFile.text = 'new' }
                }
                """);
        project.test("test", "BetaTest", """
                java.nio.file.Files.writeString(java.nio.file.Path.of("build/classes/java/main/demo/Written.class"), "new");
                """);
        project.run(VERIFY);
        assertTrue(project.passed());

        BuildResult result = project.fail(VERIFY, "-Padd");

        assertTrue(TestProject.failure(result).contains("The compiled classes of the project changed after "
                + "testGateGraph had read them: demo/Added.class is new. testGatePlan cannot go on"),
                result.getOutput());
        assertNull(result.task(":test"));
        assertFalse(project.exists(RECEIPT));
    }
}
