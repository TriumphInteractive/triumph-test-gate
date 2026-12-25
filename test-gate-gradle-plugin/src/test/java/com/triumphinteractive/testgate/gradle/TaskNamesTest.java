package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The test gate keeps the reports and the marker of a test task under the name of the task. Windows and macOS take two
 * names that differ only in upper and lower case for one file, so the results of one task would count for the other.
 */
class TaskNamesTest {

    private static final String TWO_TASKS = """
            test { systemProperty 'target', 'production' }
            tasks.register('Test', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                systemProperty 'target', 'smoke'
                mustRunAfter test
            }
            """;

    @TempDir
    Path directory;

    private TestProject project(String script) {
        TestProject project = TestProject.java(directory, TWO_TASKS + script);
        // Red in one of the two tasks only.
        project.test("test", "BetaTest", """
                org.junit.jupiter.api.Assertions.assertEquals("smoke", System.getProperty("target"));
                """);
        return project;
    }

    @Test
    void tasksWhoseNamesDifferOnlyInCaseAreRejectedOnEverySystem() {
        TestProject project = project("");
        for (String[] arguments : new String[][] {{"testGateVerify"}, {"testGatePlan"},
                {"testGateMergeCoverage", "-PtestGateCollect=true"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("testGate.testTasks names the tasks 'Test' and 'test' of root "
                    + "project 'sample', whose names differ only in upper and lower case."), result.getOutput());
            assertTrue(result.getOutput().contains("Rename one of the tasks, or leave one out of testGate.testTasks."),
                    result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertNull(result.task(":Test"), result.getOutput());
            assertFalse(project.passed());
        }
    }

    @Test
    void oneOfTheTwoCanTakePart() {
        TestProject project = project("testGate.testTasks = ['Test']");
        project.runTwice("testGateVerify");
        assertTrue(project.passed());

        TestProject other = project("testGate.testTasks = ['test']");
        BuildResult red = other.fail("testGateVerify");
        assertTrue(red.getOutput().contains("failed: demo.BetaTest"), red.getOutput());
        assertFalse(other.passed());
    }
}
