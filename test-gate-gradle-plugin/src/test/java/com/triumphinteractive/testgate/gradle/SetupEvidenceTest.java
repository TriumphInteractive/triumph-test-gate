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

/**
 * A plan can be wrong about a test task: it was made before the task had its turn. So the gate accepts that a
 * participating task had nothing to run only if the task compared its complete setup with the plan in this build,
 * after everything that it depends on, and {@code testGateVerify} asks for that of every task.
 */
class SetupEvidenceTest {

    private static final String VERIFY = "testGateVerify";
    private static final String[] RECORD = {"testGateMergeCoverage", "-PtestGateCollect=true"};
    private static final String NOT_COMPARED = "testGateVerify cannot accept this run: :test did not compare itself "
            + "with the plan in this build.";

    @TempDir
    Path directory;

    /** The class path of a task without selected tests is compared, too: what it reads can decide that tests run. */
    @Test
    void aTaskWithoutSelectedTestsComparesItsClassPathAfterItsDependencies() {
        TestProject project = TestProject.java(directory, """
                def data = layout.buildDirectory.dir('generated/test-data')
                def value = providers.gradleProperty('value').getOrElse('works')
                def skip = providers.gradleProperty('skip').present
                def generate = tasks.register('generateTestData') {
                    onlyIf { !skip }
                    inputs.property('value', value)
                    outputs.dir(data)
                    mustRunAfter 'testGatePlan'
                    doLast { data.get().file('value.txt').asFile.text = value }
                }
                test.dependsOn generate
                test.classpath += files(data)
                testGatePrepareRecording.dependsOn generate
                """);
        project.run(RECORD);
        project.plan(Map.of());
        BuildResult same = project.runTwice(VERIFY);
        assertEquals(SKIPPED, same.task(":test").getOutcome());
        assertTrue(project.passed());

        // Only the test depends on this task. At plan time it has not had a chance to run yet.
        BuildResult skipped = project.fail(VERIFY, "-Pskip");
        assertTrue(TestProject.failure(skipped).contains("A condition skipped :generateTestData"), skipped.getOutput());

        // The data is written after the plan, and the plan selects nothing.
        BuildResult result = project.fail(VERIFY, "-Pvalue=broken");

        assertTrue(TestProject.failure(result).contains("The class path of :test changed while the build ran: "
                + "test-data is new or has other content."), result.getOutput());
        assertTrue(TestProject.failure(result).contains("let the tasks that describe the tests depend on it: "
                + "testGatePlan, testGatePrepareRecording, testGatePreparePart, testGateListTests, and "
                + "testGateMergeParts."),
                result.getOutput());
        assertNull(result.task(":testGateVerify"));
        assertFalse(project.passed());
    }

    /** With tests to run and without: a task that is left out of the build has shown nothing. */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void anExcludedTestTaskIsRejected(boolean selected) {
        TestProject project = TestProject.java(directory, "");
        project.run(VERIFY);
        assertTrue(project.passed());
        if (!selected) {
            project.plan(Map.of());
        }

        BuildResult result = project.fail(VERIFY, "-x", "test");

        assertTrue(TestProject.failure(result).contains("The test gate needs :test, which -x excludes."),
                result.getOutput());
        assertNull(result.task(":testGatePlan"));
        // The receipt of the run before is gone, so that nothing reads it as the result of this one.
        assertFalse(project.exists("build/test-gate/receipt.json"));
    }

    /** A condition of the build script is asked before that of the gate, so the gate never sees the task. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "test.enabled = false | true",
            "test.enabled = false | false",
            "test.onlyIf { false } | true",
            "test.onlyIf { false } | false"})
    void aTaskThatAConditionSkipsBeforeTheGateIsAskedIsNoEvidence(String script, boolean selected) {
        TestProject project = TestProject.java(directory, script);
        if (!selected) {
            project.plan(Map.of());
        }
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(VERIFY);

            assertEquals(run == 1, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(SKIPPED, result.task(":test").getOutcome());
            assertTrue(TestProject.failure(result).contains(NOT_COMPARED), result.getOutput());
            assertTrue(TestProject.failure(result).contains("out of testGate.testTasks"), result.getOutput());
            assertEquals(Set.of(), project.reports("test"));
            assertFalse(project.exists("build/test-gate/receipt.json"));
        }
    }

    /** A task that takes no part is none of the gate's business, whatever skips it. */
    @Test
    void aTaskOutsideOfTheGateMayBeSkipped() {
        TestProject project = TestProject.java(directory, """
                def smoke = tasks.register('smoke', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    enabled = false
                }
                testGate.testTasks = ['test']
                """);
        project.plan(Map.of());
        project.run(VERIFY, "smoke");
        assertTrue(project.passed());
    }

    /**
     * The named limit. If the tasks of the gate and the tests are all skipped together, no code of the gate has a say
     * and the build is green. What is left: there is no receipt, and the task that a release asks says so.
     */
    @Test
    void aBuildThatSkipsEveryTaskOfTheGateIsGreenAndHasNoReceipt() {
        TestProject project = TestProject.java(directory, """
                if (providers.gradleProperty('omit').present) {
                    tasks.matching { it.name.startsWith('testGate') || it.name == 'test' }.configureEach {
                        enabled = false
                    }
                }
                """);
        project.run(VERIFY);
        assertTrue(project.passed());

        BuildResult result = project.run(VERIFY, "-Pomit");

        assertEquals(SKIPPED, result.task(":testGatePlan").getOutcome());
        assertEquals(SKIPPED, result.task(":test").getOutcome());
        assertEquals(SKIPPED, result.task(":testGateVerify").getOutcome());
        // Not even the receipt of the run before.
        assertFalse(project.exists("build/test-gate/receipt.json"));
        BuildResult release = project.fail("testGateCheckReceipt");
        assertTrue(TestProject.failure(release).contains("There is no receipt at "), release.getOutput());
        assertTrue(TestProject.failure(release).contains("A release without it is not covered by the test gate."),
                release.getOutput());
    }

    /**
     * Gradle shows of a failed condition only that it failed. The reason why the gate stops a task is the failure of
     * the task, as it is for a check directly before the tests.
     */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void theReasonWhyATaskIsStoppedIsTheFailureOfTheTask(boolean selected) {
        TestProject project = TestProject.java(directory, """
                if (providers.gradleProperty('all').isPresent()) {
                    test.jvmArgumentProviders.add({ ['-Djunit.jupiter.conditions.deactivate=*'] }
                            as CommandLineArgumentProvider)
                }
                """);
        if (!selected) {
            project.plan(Map.of());
        }
        project.run(VERIFY);

        BuildResult result = project.fail(VERIFY, "-Pall");

        String failure = TestProject.failure(result);
        assertTrue(failure.contains("Execution failed for task ':test'"), result.getOutput());
        assertTrue(failure.contains("gives the test JVM '-Djunit.jupiter.conditions.deactivate=*'. The test gate must "
                + "know the junit.* system properties"), result.getOutput());
        assertFalse(result.getOutput().contains("Could not evaluate onlyIf predicate"), result.getOutput());
        assertEquals(List.of(), List.copyOf(project.reports("test")));
        assertFalse(project.passed());
    }
}
