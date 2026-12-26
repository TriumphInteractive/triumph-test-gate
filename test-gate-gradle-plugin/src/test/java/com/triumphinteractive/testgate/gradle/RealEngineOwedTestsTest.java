package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that the baseline ran and that no task runs after an edit, while every class still has a result somewhere. With
 * the published plugin, the real engine, and the real recorder.
 */
class RealEngineOwedTestsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String WORD_TEST = RealEngineResultsTest.WORD_TEST;
    private static final String TWO_TASKS = """
            test { useJUnitPlatform { excludeTags 'slow' } }
            tasks.register('slowTest', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                useJUnitPlatform { includeTags 'slow' }
            }
            testGate.testTasks = ['test', 'slowTest']
            """;

    @TempDir
    Path directory;

    /** One commit adds a task for slow tests, gives a test its tag, and disables it. */
    @Test
    void testThatMovesToANewTaskAndIsDisabledFailsTheGate() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        String test = """
                package demo;
                import org.junit.jupiter.api.*;
                class WordTest {
                    @Test void smoke() { Assertions.assertEquals("word", new Word().say()); }
                    %s @Test void handlesRefunds() { Assertions.assertEquals(4, new Word().say().length()); }
                }
                """;
        project.write(WORD_TEST, test.formatted(""));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        String script = project.read("build.gradle");
        assertTrue(script.contains("test { useJUnitPlatform() }"), script);
        project.write("build.gradle", script.replace("test { useJUnitPlatform() }\n", TWO_TASKS));
        project.write(WORD_TEST, test.formatted("@Tag(\"slow\") @Disabled"));
        BuildResult lost = project.fail(VERIFY);
        // Both tasks have a result of the class, and Gradle found nothing wrong.
        assertTrue(project.reports("test").contains("demo.WordTest"));
        assertEquals(Set.of("demo.WordTest"), project.reports("slowTest"));
        assertTrue(lost.getOutput().contains("NEW_SKIP: demo.WordTest skipped 'handlesRefunds()' 1 times in :slowTest, "
                + "and 0 times in the baseline."), lost.getOutput());
        assertFalse(project.passed());

        // The same change with a test that runs.
        project.write(WORD_TEST, test.formatted("@Tag(\"slow\")"));
        project.run(VERIFY);
        assertTrue(project.passed());
    }

    /** One commit makes a test class abstract. The only class that inherits its tests was disabled before. */
    @Test
    void testsThatOnlyADisabledClassInheritsFailTheGate() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        String storage = """
                package demo;
                import org.junit.jupiter.api.*;
                %s class WordTest {
                    @Test void roundTrip() { Assertions.assertEquals("word", new Word().say()); }
                    @Nested class Queries { @Test void filter() { Assertions.assertNotNull(new Word().say()); } }
                }
                """;
        String remote = "src/test/java/demo/RemoteTest.java";
        project.write(WORD_TEST, storage.formatted(""));
        project.write(remote, "package demo;\n@org.junit.jupiter.api.Disabled(\"no service\")\n"
                + "class RemoteTest extends WordTest { }\n");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        project.write(WORD_TEST, storage.formatted("abstract"));
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("TEST_NOT_EXECUTED: demo.WordTest ran 'roundTrip()' 1 times in :test in "
                + "the baseline."), lost.getOutput());
        assertFalse(project.passed());

        // The class that inherits the tests runs them now.
        project.write(remote, "package demo;\nclass RemoteTest extends WordTest { }\n");
        project.run(VERIFY);
        assertTrue(project.passed());
    }
}
