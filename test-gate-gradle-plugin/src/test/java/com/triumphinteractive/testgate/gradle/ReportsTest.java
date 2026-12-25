package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Gradle lets several test tasks write their reports into one directory. The gate reads the reports that the tests of
 * its own task wrote, whatever another task puts there before or after them.
 */
class ReportsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    /** A second task with the classes of the first one and with its report directory. */
    private static final String TWIN = """
            tasks.register('%s', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                reports.junitXml.outputLocation = layout.buildDirectory.dir('test-results/test')
                systemProperty 'twin', 'true'
            }
            """;
    private static final String RED_IN_TEST =
            "if (System.getProperty(\"twin\") == null) { throw new AssertionError(\"red in the task test\"); }";

    @TempDir
    Path directory;

    private static List<String> order(BuildResult result) {
        return result.getTasks().stream().map(BuildTask::getPath)
                .filter(path -> Set.of(":testGatePlan", ":test", ":smoke", ":testGateVerify").contains(path)).toList();
    }

    @Test
    void aTaskThatRunsLaterCannotReplaceTheReportOfAFailedTest() {
        TestProject project = TestProject.java(directory, TWIN.formatted("smoke") + """
                testGate.testTasks = ['test']
                tasks.named('smoke') { mustRunAfter 'test' }
                tasks.named('testGateVerify') { mustRunAfter 'smoke' }
                """);
        project.test("test", "BetaTest", RED_IN_TEST);
        // The second build starts from the configuration cache.
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(VERIFY, "smoke");
            assertEquals(run == 1, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(List.of(":testGatePlan", ":test", ":smoke", ":testGateVerify"), order(result));
            assertTrue(result.getOutput().contains("failed: demo.BetaTest"), result.getOutput());
            assertFalse(project.passed());
            // The report that everybody sees is the green one of the later task.
            assertTrue(project.read("build/test-results/test/TEST-demo.BetaTest.xml").contains(" failures=\"0\""));
            assertTrue(project.read("build/test-gate/reports/test/TEST-demo.BetaTest.xml").contains(" failures=\"1\""));
        }
    }

    @Test
    void reportsOfATaskThatRanBeforeAreNotThoseOfTheGate() {
        TestProject project = TestProject.java(directory, TWIN.formatted("smoke") + """
                testGate.testTasks = ['test']
                tasks.named('smoke') { mustRunAfter 'testGatePlan' }
                test { mustRunAfter 'smoke'; exclude '**/Beta*' }
                """);
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.BetaTest")));
        BuildResult result = project.fail(VERIFY, "smoke");
        assertEquals(List.of(":testGatePlan", ":smoke", ":test", ":testGateVerify"), order(result));
        // Gradle removes the reports that it finds when it writes those of a task, so this one was safe before, too.
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
        assertTrue(result.getOutput().contains("not executed: demo.BetaTest"), result.getOutput());
        assertFalse(project.passed());
    }

    /** Both tasks belong to the gate, so each test class has two results, and each task its own. */
    @Test
    void tasksOfTheGateMayShareADirectory() {
        TestProject project = TestProject.java(directory, TWIN.formatted("twin"));
        project.test("test", "BetaTest", RED_IN_TEST);
        BuildResult red = project.fail(VERIFY, "--parallel");
        assertTrue(red.getOutput().contains("failed: demo.BetaTest"), red.getOutput());
        assertFalse(project.passed());

        project.test("test", "BetaTest", "");
        project.runTwice(VERIFY, "--parallel");
        assertEquals(List.of(":test demo.AlphaTest", ":test demo.BetaTest", ":twin demo.AlphaTest",
                ":twin demo.BetaTest"), project.json("build/test-gate/receipt.json").get("executed"));
        String root = project.directory.toString().replace('\\', '/');
        assertEquals(Map.of(":test", root + "/build/test-gate/reports/test",
                ":twin", root + "/build/test-gate/reports/twin"), project.request("verify").get("junitXml"));

        // A plan for one of the two: the reports of the other one are no evidence for it.
        project.plan(Map.of(":twin", List.of("demo.AlphaTest"), ":test", List.of("demo.BetaTest")));
        project.run(VERIFY, "--parallel");
        assertEquals(List.of(":test demo.BetaTest", ":twin demo.AlphaTest"),
                project.json("build/test-gate/receipt.json").get("executed"));

        // The stub engine accepts a recording only if each task has a report for exactly the tests in its shards.
        project.runTwice(MERGE, COLLECT, "--parallel");
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        assertEquals(project.request("verify").get("junitXml"), project.request("merge").get("junitXml"));
    }

    /**
     * The copies rely on this: while the tests of a task run and until its reports are copied, no other task writes
     * into its report directory. Gradle does not run two tasks at the same time that declare one output directory.
     * Each test here fails if it finds the mark of another one that is still running, and the control with separate
     * directories shows that the tasks do run at the same time otherwise: there each waits for the other.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void gradleRunsTasksWithOneReportDirectoryOneAfterTheOther(boolean shared) {
        TestProject project = TestProject.java(directory, """
                ['second', 'third'].each { name ->
                    tasks.register(name, Test) {
                        testClassesDirs = sourceSets.test.output.classesDirs
                        classpath = sourceSets.test.runtimeClasspath
                        if (%s) {
                            reports.junitXml.outputLocation = layout.buildDirectory.dir('test-results/test')
                        }
                    }
                }
                tasks.withType(Test).configureEach {
                    systemProperty 'marks', layout.projectDirectory.dir('marks').asFile.path
                    systemProperty 'together', '%s'
                }
                """.formatted(shared, !shared));
        project.write("marks/keep.txt", "");
        project.test("test", "AlphaTest", """
                java.nio.file.Path marks = java.nio.file.Path.of(System.getProperty("marks"));
                java.nio.file.Path mine = java.nio.file.Files.createTempFile(marks, "running", ".txt");
                try {
                    long end = System.nanoTime() + 60_000_000_000L;
                    if (Boolean.getBoolean("together")) {
                        while (true) {
                            try (var files = java.nio.file.Files.list(marks)) {
                                if (files.count() == 4) { break; }
                            }
                            if (System.nanoTime() > end) { throw new AssertionError("the other tasks never came"); }
                            Thread.sleep(50);
                        }
                        Thread.sleep(1000);
                    } else {
                        Thread.sleep(1500);
                        try (var files = java.nio.file.Files.list(marks)) {
                            org.junit.jupiter.api.Assertions.assertEquals(2, files.count(), "another task is running");
                        }
                    }
                } finally {
                    java.nio.file.Files.delete(mine);
                }
                """);
        project.runTwice(VERIFY, "--parallel", "--max-workers=4");
        assertEquals(List.of(":second demo.AlphaTest", ":second demo.BetaTest", ":test demo.AlphaTest",
                ":test demo.BetaTest", ":third demo.AlphaTest", ":third demo.BetaTest"),
                project.json("build/test-gate/receipt.json").get("executed"));
    }
}
