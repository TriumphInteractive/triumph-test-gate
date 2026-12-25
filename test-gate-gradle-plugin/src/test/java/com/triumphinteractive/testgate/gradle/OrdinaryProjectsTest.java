package com.triumphinteractive.testgate.gradle;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Things that ordinary builds do, and that the gate must neither break nor answer with a needless full run. */
class OrdinaryProjectsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";

    @TempDir
    Path directory;

    private static String[] arguments(String task) {
        return task.equals(MERGE) ? new String[] {MERGE, COLLECT} : new String[] {VERIFY};
    }

    @ParameterizedTest
    @ValueSource(strings = {VERIFY, MERGE})
    void testsMayWriteIntoTheOutputDirectoriesOfTheProject(String task) {
        TestProject project = TestProject.java(directory, "");
        project.test("test", "AlphaTest", """
                java.nio.file.Path classes = java.nio.file.Path.of("build/classes/java/test");
                java.nio.file.Files.writeString(java.nio.file.Path.of("build/resources/test/written.txt"),
                        String.valueOf(System.nanoTime()));
                java.nio.file.Files.writeString(classes.resolve("written.txt"), String.valueOf(System.nanoTime()));
                java.nio.file.Path source =
                        java.nio.file.Files.createTempDirectory("generated").resolve("Generated.java");
                java.nio.file.Files.writeString(source, "package demo; public class Generated { }");
                org.junit.jupiter.api.Assertions.assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler()
                        .run(null, null, null, "-d", classes.toString(), source.toString()));
                """);
        project.write("src/test/resources/keep.txt", "the directory must exist");
        // The second run finds the files of the first one.
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.run(arguments(task));
            assertEquals(SUCCESS, result.task(":test").getOutcome());
            assertTrue(project.exists("build/classes/java/test/demo/Generated.class"));
            assertTrue(project.exists("build/test-gate/executions/test.txt"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {VERIFY, MERGE})
    void doesNotConfigureTasksThatDoNotRun(String task) {
        TestProject project = TestProject.java(directory, """
                tasks.register('broken') { throw new GradleException('The gate configured an unrelated task.') }
                """);
        project.run(arguments(task));
    }

    @Test
    void gateNeedsNoRecorder() throws Exception {
        TestProject project = TestProject.java(directory, "");
        try (var files = java.nio.file.Files.walk(directory.resolve("stub/repo"))) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (file.toString().contains("test-gate-runtime")) {
                    java.nio.file.Files.delete(file);
                }
            }
        }
        project.runTwice(VERIFY);
        assertTrue(project.passed());
    }

    @Test
    void reportingTasksWorkWithoutAGitRepositoryOrAnEngine() throws Exception {
        TestProject project = TestProject.java(directory, "");
        java.nio.file.Files.delete(directory.resolve(".git"));
        String output = project.run("tasks", "--all", "help", "--task", VERIFY, "projects", "properties").getOutput();
        for (String task : List.of("testGateGraph", "testGatePlan", VERIFY, MERGE, "testGateExplain",
                "testGateClearKillSwitch")) {
            assertTrue(output.contains(task + " - "), task + " has no description:\n" + output);
        }
        assertFalse(output.contains("testGatePrepareRecording - "), output);
    }

    @Test
    void suiteThatGetsTheProjectAsAJarHasTheSameLibrariesInARecordingAndInAGateRun() {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                def generated = tasks.register('generateFacts') {
                    def output = layout.buildDirectory.dir('facts')
                    outputs.dir(output)
                    doLast { new File(output.get().asFile, 'facts.txt').text = 'fact' }
                }
                sourceSets.main.output.dir(generated)
                """);
        project.test("integrationTest", "FlowTest", "new Calculator();");
        project.run(MERGE, COLLECT);
        Object recorded = project.request("merge").get("testTasks");
        project.run(VERIFY);
        assertEquals(recorded, project.request("plan").get("testTasks"));
    }

    /**
     * A recording runs with the class directories in the place of the jar, and the plan does not compare the jar. Both
     * are only right for a jar that is a plain copy of the directories.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "jar { exclude '**/Unused.class' } | demo/Unused.class is not in the jar",
            "jar { from 'extra' } | added.txt is only in the jar",
            "jar { filesMatching('note.txt') { filter { it.replace('one', 'two') } } } "
                    + "| note.txt has other content in the jar",
            "jar { eachFile { if (it.path.startsWith('demo/')) { it.path = 'moved/' + it.path } } } "
                    + "| demo/Calculator.class is not in the jar, demo/Unused.class is not in the jar, "
                    + "moved/demo/Calculator.class is only in the jar, moved/demo/Unused.class is only in the jar"})
    void projectJarOnATestClassPathMustBeAPlainCopyOfTheDirectories(String script, String difference) {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                """ + script);
        project.write("src/main/java/demo/Unused.java", "package demo; class Unused { }");
        project.write("src/main/resources/note.txt", "one");
        project.write("extra/added.txt", "more");
        project.test("integrationTest", "FlowTest", "");
        for (String task : List.of(MERGE, VERIFY)) {
            BuildResult result = project.fail(arguments(task));
            assertTrue(result.getOutput().contains("The test gate cannot follow :integrationTest: its class path has "
                    + "sample.jar of this project, and that jar is not a plain copy of the class and resource "
                    + "directories that it is built from: " + difference + ". "), result.getOutput());
            assertFalse(project.exists("build/test-gate/executions/integrationTest.txt"));
            assertEquals(Set.of(), project.reports("integrationTest"));
            assertFalse(project.passed());
            assertFalse(project.exists(".test-gate/baseline/receipt.json"));
        }
    }

    @Test
    void customSourceSetsWithATaskOfTheirOwnAndSharedHelpers() {
        TestProject project = TestProject.java(directory, """
                sourceSets {
                    testSupport
                    integrationTest {
                        compileClasspath += sourceSets.main.output + sourceSets.testSupport.output
                        runtimeClasspath += sourceSets.main.output + sourceSets.testSupport.output
                    }
                }
                configurations {
                    integrationTestImplementation.extendsFrom testImplementation
                    integrationTestRuntimeOnly.extendsFrom testRuntimeOnly
                }
                tasks.register('integrationTest', Test) {
                    testClassesDirs = sourceSets.integrationTest.output.classesDirs
                    classpath = sourceSets.integrationTest.runtimeClasspath
                }
                """);
        project.write("src/testSupport/java/demo/Support.java", "package demo;\npublic class Support { }\n");
        project.test("integrationTest", "FlowTest", "new Calculator(); new Support();");
        project.runTwice(MERGE, COLLECT, "--parallel");
        Map<?, ?> layout = (Map<?, ?>) project.request("merge").get("project");
        String root = project.directory.toString().replace('\\', '/') + "/";
        assertEquals(List.of("src/integrationTest/java", "src/test/java"), ((List<?>) layout.get("testSourceDirs"))
                .stream().map(path -> ((String) path).replace(root, "")).toList());
        project.plan(Map.of(":integrationTest", List.of("demo.FlowTest")));
        project.runTwice(VERIFY, "--parallel");
        assertEquals(Set.of("demo.FlowTest"), project.reports("integrationTest"));
        assertEquals(project.request("merge").get("testTasks"), project.request("plan").get("testTasks"));
    }

    @Test
    void gatesAProjectOfAnIncludedBuild() {
        TestProject included = TestProject.java(directory.resolve("included"), "");
        TestProject root = new TestProject(directory.resolve("root"));
        root.write("settings.gradle", "rootProject.name = 'root'\nincludeBuild '../included'\n");
        root.write("build.gradle", "");
        BuildResult result = root.runTwice(":included:testGateVerify");
        assertEquals(SUCCESS, result.task(":included:testGateVerify").getOutcome());
        assertTrue(included.passed());
        BuildResult filtered = root.fail(":included:testGateVerify", ":included:test", "--tests", "*AlphaTest");
        assertTrue(filtered.getOutput().contains(":test would run only [*AlphaTest]"),
                filtered.getOutput());
        root.runTwice(":included:testGateMergeCoverage", COLLECT);
        assertTrue(included.exists(".test-gate/baseline/receipt.json"));
    }

    @Test
    void configuresOnDemand() {
        TestProject project = new TestProject(directory);
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'a', 'b'\n");
        for (String name : List.of("a", "b")) {
            project.write(name + "/build.gradle", """
                    plugins {
                        id 'java-library'
                        id 'com.triumphinteractive.test-gate'
                    }
                    repositories { maven { url = uri("${rootDir}/stub/repo") } }
                    """ + TestProject.JUNIT);
            project.write(name + "/src/test/java/" + name + "/OneTest.java", """
                    package %s;
                    class OneTest { @org.junit.jupiter.api.Test void works() { } }
                    """.formatted(name));
        }
        BuildResult result = project.run(":a:testGateVerify", "--configure-on-demand", "--parallel");
        assertEquals(SUCCESS, result.task(":a:testGateVerify").getOutcome());
        assertFalse(project.exists("b/build"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "test { testNameIncludePatterns = ['*AlphaTest'] }",
            "test { doFirst { testNameIncludePatterns = ['*AlphaTest'] } }",
            "test { doFirst { testNameIncludePatterns = ['*AlphaTest'] }; doLast { testNameIncludePatterns = [] } }"})
    void patternsOfTheTestsOptionAreRejectedAlsoIfABuildScriptSetsThem(String script) {
        TestProject project = TestProject.java(directory, script);
        for (String task : List.of(VERIFY, MERGE)) {
            BuildResult result = project.fail(arguments(task));
            assertTrue(result.getOutput().contains("--tests"), result.getOutput());
            assertFalse(project.exists("build/test-gate/executions/test.txt"));
        }
    }
}
