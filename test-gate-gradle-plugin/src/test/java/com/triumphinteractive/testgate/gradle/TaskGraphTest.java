package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Dependencies on tasks of other projects by their path. Since some version after 9.0.0, Gradle can no longer look up
 * such a path when the task graph is ready, which is when the gate asks what depends on what.
 */
class TaskGraphTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";

    @TempDir
    Path directory;

    /** A path in each place where the gate asks: a test task, a compiler, a library, a class path entry. */
    private TestProject withPaths() {
        TestProject project = TestProject.java(directory, """
                dependencies {
                    implementation project(':lib')
                    testRuntimeOnly files('other/build/data').builtBy(':other:data')
                }
                tasks.named('test') { dependsOn ':other:start' }
                tasks.named('compileJava') { dependsOn ':other:generate' }
                """);
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'lib', 'other'\n");
        project.write("lib/build.gradle", """
                plugins { id 'java-library' }
                tasks.named('jar') { dependsOn ':other:deep' }
                """);
        project.write("other/build.gradle", """
                ['start', 'generate', 'deep'].each { tasks.register(it) { doLast { } } }
                tasks.register('data') {
                    def data = layout.buildDirectory.file('data/value.txt')
                    outputs.dir(layout.buildDirectory.dir('data'))
                    doLast { data.get().asFile.text = 'value' }
                }
                """);
        return project;
    }

    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void acceptsPathsOfOtherProjectsAndStillRefusesExclusions(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = withPaths().gradleVersion(version.isEmpty() ? null : version);
        for (List<String> run : List.of(List.of(MERGE, COLLECT), List.of(VERIFY))) {
            BuildResult result = project.runTwice(run.toArray(String[]::new));
            assertEquals(SUCCESS, result.task(":test").getOutcome());
            // Gradle documents the tasks that it gives here as part of the graph, and an excluded one is not.
            for (String task : List.of("start", "generate", "deep", "data")) {
                BuildResult excluded = project.fail(
                        Stream.concat(run.stream(), Stream.of("-x", ":other:" + task)).toArray(String[]::new));
                assertTrue(excluded.getOutput().contains("The test gate needs :other:" + task
                        + ", which -x excludes."), excluded.getOutput());
            }
        }
        assertFalse(project.passed());
        project.run(VERIFY, "-x", "javadoc", "--configure-on-demand");
        assertTrue(project.passed());
    }

    /**
     * A build that has the plugins of this one runs before the task graph of this one is ready, and Gradle keeps no
     * dependencies of its tasks.
     */
    @Test
    void acceptsATaskThatHasRunForThePluginsOfTheBuild() {
        TestProject project = TestProject.java(directory,
                "tasks.named('test') { dependsOn gradle.includedBuild('logic').task(':note') }\n");
        project.write("build.gradle",
                project.read("build.gradle").replaceFirst("plugins \\{", "plugins {\nid 'conventions'"));
        project.write("settings.gradle", """
                pluginManagement { includeBuild 'logic' }
                rootProject.name = 'sample'
                """);
        project.write("logic/settings.gradle", "rootProject.name = 'logic'\n");
        project.write("logic/build.gradle", """
                plugins { id 'groovy-gradle-plugin' }
                def note = tasks.register('note') { doLast { } }
                tasks.named('jar') { dependsOn note }
                """);
        project.write("logic/src/main/groovy/conventions.gradle", "");
        for (String[] arguments : new String[][] {{MERGE, COLLECT}, {VERIFY}}) {
            assertEquals(SUCCESS, project.run(arguments).task(":test").getOutcome());
        }
        assertTrue(project.passed());
    }

    /** The jar on the class path of the tests has been built for the plugins, before the gate could observe it. */
    @Test
    void acceptsALibraryOfTheBuildThatHasThePluginsOfThisOne() {
        TestProject project = TestProject.java(directory, "dependencies { implementation 'com.example:logic:1.0' }\n");
        project.write("build.gradle",
                project.read("build.gradle").replaceFirst("plugins \\{", "plugins {\nid 'conventions'"));
        project.write("settings.gradle", """
                pluginManagement { includeBuild 'logic' }
                rootProject.name = 'sample'
                includeBuild 'logic'
                """);
        project.write("logic/settings.gradle", "rootProject.name = 'logic'\n");
        project.write("logic/build.gradle", """
                plugins { id 'groovy-gradle-plugin' }
                group = 'com.example'
                version = '1.0'
                """);
        project.write("logic/src/main/groovy/conventions.gradle", "");
        String word = "package logic;\npublic class Word { public static String text() { return \"%s\"; } }\n";
        project.write("logic/src/main/java/logic/Word.java", word.formatted("one"));
        project.test("test", "WordTest",
                "org.junit.jupiter.api.Assertions.assertEquals(\"one\", logic.Word.text());");
        for (String[] arguments : new String[][] {{MERGE, COLLECT}, {VERIFY}}) {
            assertEquals(SUCCESS, project.runTwice(arguments).task(":test").getOutcome());
        }
        assertTrue(project.passed());

        project.write("logic/src/main/java/logic/Word.java", word.formatted("two"));
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("failed: demo.WordTest"), red.getOutput());
        // The old class is in the jar, and the source has the third word.
        project.write("logic/src/main/java/logic/Word.java", word.formatted("three"));
        project.append("logic/build.gradle", "compileJava.onlyIf { false }\n");
        for (List<String> run : List.of(List.of(VERIFY), List.of(MERGE, COLLECT))) {
            BuildResult skipped = project.fail(run.toArray(String[]::new));
            assertTrue(skipped.getOutput().contains("A condition skipped :logic:compileJava (of another build), which "
                    + "ran for the plugins of this build"), skipped.getOutput());
            assertFalse(project.passed());
        }
    }
}
