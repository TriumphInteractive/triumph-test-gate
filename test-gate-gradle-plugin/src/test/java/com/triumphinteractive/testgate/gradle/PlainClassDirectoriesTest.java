package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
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
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A test task whose class directories are plain files, which do not say who writes them. The graph must not be made
 * before the classes are there: the gate would know nothing about these tests, and pass without them.
 */
class PlainClassDirectoriesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SHARED = "shared/src/test/java/shared/";

    @TempDir
    Path directory;

    /** The root project is gated, and its task {@code it} runs the test classes of the project {@code shared}. */
    private TestProject withShared(String script) {
        TestProject project = TestProject.java(directory, """
                tasks.register('it', Test) {
                    testClassesDirs = files('shared/build/classes/java/test')
                    classpath = testClassesDirs + sourceSets.test.runtimeClasspath
                    %s
                }
                """.formatted(script));
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'shared'\n");
        project.write("shared/build.gradle", "plugins { id 'java-library' }\n" + TestProject.JUNIT);
        shared(project, "OneTest", "");
        return project;
    }

    private static void shared(TestProject project, String name, String body) {
        project.write(SHARED + name + ".java", """
                package shared;
                class %s { @org.junit.jupiter.api.Test void works() { %s } }
                """.formatted(name, body));
    }

    private static List<?> known(TestProject project, String task) {
        return (List<?>) ((Map<?, ?>) project.json("build/test-gate/run.json").get("classFiles")).get(task);
    }

    /** On a clean checkout, and with the old classes of an earlier build. */
    @ParameterizedTest
    @ValueSource(strings = {
            "dependsOn ':shared:compileTestJava'",
            "dependsOn ':shared:testClasses'",
            "dependsOn project(':shared').tasks.named('testClasses')"})
    void graphWaitsForTheCompilerThatTheTestTaskDependsOn(String script) {
        TestProject project = withShared(script);
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            shared(project, "NewTest" + arguments.length, "");
            BuildResult result = project.runTwice(arguments);
            assertEquals(SUCCESS, result.task(":it").getOutcome());
            assertTrue(known(project, ":it").contains("shared/NewTest" + arguments.length + ".class"),
                    known(project, ":it").toString());
        }
        assertEquals(Set.of("shared.NewTest1", "shared.NewTest2", "shared.OneTest"), project.reports("it"));

        BuildResult excluded = project.fail(VERIFY, "-x", ":shared:compileTestJava");
        assertTrue(excluded.getOutput().contains("The test gate needs :shared:compileTestJava, which -x excludes."),
                excluded.getOutput());
        project.append("shared/build.gradle", "compileTestJava.onlyIf { false }\n");
        BuildResult skipped = project.fail(VERIFY);
        assertTrue(skipped.getOutput().contains("A condition skipped :shared:compileTestJava. testGateGraph cannot "
                + "go on"), skipped.getOutput());
        assertFalse(project.passed());
    }

    /** A preview has no test task in its task graph. */
    @Test
    void previewKnowsTheClassesToo() {
        TestProject project = withShared("dependsOn ':shared:compileTestJava'");
        BuildResult result = project.run("testGatePlan");
        assertEquals(SUCCESS, result.task(":shared:compileTestJava").getOutcome());
        assertNull(result.task(":it"));
    }

    /** The compiler of the project itself, which belongs to no source set, behind a task without outputs. */
    @Test
    void compilerOfNoSourceSetRunsBeforeTheGraph() {
        TestProject project = TestProject.java(directory, """
                def compileIt = tasks.register('compileIt', JavaCompile) {
                    source = 'src/it/java'
                    classpath = sourceSets.test.compileClasspath
                    destinationDirectory = layout.buildDirectory.dir('it')
                }
                def prepareIt = tasks.register('prepareIt') { dependsOn compileIt }
                tasks.register('it', Test) {
                    testClassesDirs = files(layout.buildDirectory.dir('it').get().asFile)
                    classpath = testClassesDirs + sourceSets.test.runtimeClasspath
                    dependsOn prepareIt
                }
                """);
        project.test("it", "FlowTest", "");
        // Without the test task in the task graph, nothing else would build them.
        assertEquals(SUCCESS, project.run("testGatePlan").task(":compileIt").getOutcome());
        assertFalse(project.fail("testGatePlan", "-x", "compileIt").getOutput().contains("has no class file"));
        for (String[] arguments : new String[][] {{MERGE, COLLECT}, {VERIFY}}) {
            BuildResult result = project.runTwice(arguments);
            assertEquals(SUCCESS, result.task(":it").getOutcome());
            assertEquals(List.of("demo/FlowTest.class"), known(project, ":it"));
        }
    }
}
