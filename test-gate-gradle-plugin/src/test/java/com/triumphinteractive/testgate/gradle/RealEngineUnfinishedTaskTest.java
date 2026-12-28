package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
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

/** Test tasks that run no test in a gate run in one build, with the published plugin and the real engine. */
class RealEngineUnfinishedTaskTest {

    private static final String VERIFY = "testGateVerify";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String RECEIPT = "build/test-gate/receipt.json";

    @TempDir
    Path directory;

    /** The build script can end a task before its tests. Then nobody knows whether another test engine finds one. */
    @Test
    void aTaskWithoutAKnownTestThatEndsBeforeItsTestsIsNoGreenRun() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test { useJUnitPlatform() }
                sourceSets { scripts }
                tasks.register('scriptTest', Test) {
                    testClassesDirs = sourceSets.scripts.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath + sourceSets.scripts.output
                    useJUnitPlatform()
                    failOnNoDiscoveredTests = false
                    if (providers.gradleProperty('stop').present) {
                        doFirst { throw new StopExecutionException() }
                    }
                    if (providers.gradleProperty('off').present) { enabled = false }
                    if (providers.gradleProperty('none').present) { exclude '**' }
                }
                """);
        project.write("src/scripts/java/demo/Script.java", "package demo;\nclass Script { }\n");
        RealEngineClassPathTest.commit(directory);

        BuildResult stopped = project.fail(VERIFY, "-Pstop");
        assertEquals(SUCCESS, stopped.task(":scriptTest").getOutcome());
        String failure = TestProject.failure(stopped);
        assertTrue(failure.contains("TASK_NOT_EXECUTED: :scriptTest did not run, or did not finish."), failure);
        assertEquals("FAILED", project.json(RECEIPT).get("outcome"));

        // It looks for tests and finds none.
        project.run(VERIFY);
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        assertEquals(List.of(":scriptTest", ":test"), project.json(SELECTION).get("tasksToFinish"));
        assertTrue(project.passed());
        assertTrue(project.exists("build/test-gate/executions/scriptTest.txt"));

        // Disabled, it does not even compare its setup with the plan.
        BuildResult disabled = project.fail(VERIFY, "-Poff");
        assertEquals(SKIPPED, disabled.task(":scriptTest").getOutcome());
        assertTrue(TestProject.failure(disabled).contains(":scriptTest did not compare itself with the plan"),
                TestProject.failure(disabled));
        assertFalse(project.exists(RECEIPT));

        // Without a class file there is nothing that a test engine could look at.
        project.run(VERIFY, "-Pnone");
        assertRanNothing(project, "scriptTest");
        assertEquals(List.of(":test"), project.json(SELECTION).get("tasksToFinish"));
        assertTrue(project.passed());
    }

    /**
     * Gradle skipped the actions of the task, because it has no class file. The outcome does not tell: it is not
     * NO-SOURCE if Gradle removed the reports of an earlier build.
     */
    private static void assertRanNothing(TestProject project, String task) {
        assertFalse(project.exists("build/test-gate/executions/" + task + ".txt"));
        assertEquals(Set.of(), project.reports(task));
    }

    /** The task shares its classes with another one and waits for tests that nobody has written yet. */
    @Test
    void aTaskWhosePatternLeavesOutEveryClassPasses() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test { useJUnitPlatform() }
                tasks.register('againTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform()
                    include '**/*Nightly*'
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        project.test("test", "LateTest", "");
        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"));
        assertEquals(Map.of(":test", List.of("demo.LateTest"), ":againTest", List.of("demo.LateTest")),
                project.json(SELECTION).get("selectedTests"));
        assertRanNothing(project, "againTest");
        assertEquals(Set.of("demo.LateTest"), project.reports("test"));
        assertTrue(project.passed());
    }
}
