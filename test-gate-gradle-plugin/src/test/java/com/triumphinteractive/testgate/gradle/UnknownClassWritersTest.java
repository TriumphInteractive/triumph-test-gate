package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Class directories of a test task whose writer the graph cannot wait for, because the build does not say who it is. */
class UnknownClassWritersTest {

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

    /** An included build has a task graph of its own, and a string cannot name its tasks. */
    @Test
    void classesOfAnIncludedBuildNeedADeclaredProducer() {
        String producer = "gradle.includedBuild('shared').task(':compileTestJava')";
        TestProject project = withShared("dependsOn " + producer);
        project.write("settings.gradle", "rootProject.name = 'sample'\nincludeBuild 'shared'\n");
        project.write("shared/settings.gradle", "rootProject.name = 'shared'\n");
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains(":shared:compileTestJava (of another build) writes to the classes "
                    + "of :it, but testGateGraph does not wait for it."), result.getOutput());
            assertFalse(project.passed());
        }
        project.write("build.gradle", project.read("build.gradle").replace(
                "files('shared/build/classes/java/test')",
                "files('shared/build/classes/java/test').builtBy(" + producer + ")"));
        project.run(VERIFY);
        assertEquals(List.of("shared/OneTest.class"), known(project, ":it"));
    }

    /** A task that does not declare what it writes: only the class files themselves show it. */
    @Test
    void classesThatAppearAfterThePlanStopTheTask() {
        TestProject project = withShared("");
        project.append("build.gradle", """
                def place = tasks.register('place') {
                    def from = file('shared/build/classes/java/main-tests')
                    def to = file('shared/build/classes/java/test')
                    dependsOn ':shared:compileTestJava'
                    mustRunAfter 'testGatePlan', 'testGatePrepareRecording'
                    doLast {
                        to.mkdirs()
                        from.eachFileRecurse(groovy.io.FileType.FILES) {
                            def target = new File(to, from.toPath().relativize(it.toPath()).toString())
                            target.parentFile.mkdirs()
                            target.bytes = it.bytes
                        }
                    }
                }
                tasks.named('it') { dependsOn place }
                """);
        project.append("shared/build.gradle",
                "compileTestJava.destinationDirectory = layout.buildDirectory.dir('classes/java/main-tests')\n");
        // An old class, so that the task is not empty, and a plan that has nothing for the task.
        project.run(":place");
        shared(project, "NewTest", "");
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}}) {
            deleteIfThere("shared/build/classes/java/test/shared/NewTest.class");
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains("The test gate does not know shared/NewTest.class, which :it "
                    + "looks at"), result.getOutput());
            assertFalse(project.passed());
        }
        assertFalse(project.exists(".test-gate/baseline/receipt.json"));
    }

    private void deleteIfThere(String path) {
        try {
            Files.deleteIfExists(directory.resolve(path));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Nothing in the build writes the classes: not there, and there from an earlier build. */
    @Test
    void directoryThatNoTaskWritesIsNamed() {
        TestProject project = withShared("");
        for (String[] arguments : new String[][] {{VERIFY}, {MERGE, COLLECT}, {"testGatePlan"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().contains(":it has no class file, and the test gate knows no task that "
                    + "writes to "), result.getOutput());
            assertTrue(result.getOutput().contains("builtBy"), result.getOutput());
            assertNull(result.task(":it"), result.getOutput());
            assertFalse(project.passed());
        }
        project.run(":shared:testClasses");
        BuildResult old = project.runTwice(VERIFY);
        assertTrue(old.getOutput().contains("Note: the test gate knows no task that writes to "), old.getOutput());
        assertEquals(SUCCESS, old.task(":it").getOutcome());
    }

    /** A builder without outputs stands for what it depends on, and not for the other directories of the task. */
    @Test
    void knownWriterOfOneDirectoryDoesNotHideAnother() {
        TestProject project = withShared("testClassesDirs = files('build/classes/java/test').builtBy('testClasses')"
                + " + files('shared/build/classes/java/test')");
        for (boolean old : new boolean[] {false, true}) {
            if (old) {
                project.run(":shared:testClasses");
            }
            for (String[] arguments : new String[][] {{"testGatePlan"}, {VERIFY}, {MERGE, COLLECT}}) {
                assertEquals(List.of(project.directory.resolve("shared/build/classes/java/test").toString()),
                        project.run(arguments).getOutput().lines()
                                .filter(line -> line.contains("knows no task that writes to "))
                                .map(line -> line.replaceAll(".* writes to |, where :it has its tests.*", "")).toList());
            }
        }
        project.write("build.gradle", project.read("build.gradle").replace(
                "+ files('shared/build/classes/java/test')",
                "+ files('shared/build/classes/java/test').builtBy(':shared:testClasses')"));
        assertFalse(project.run(VERIFY).getOutput().contains("Note: "));
    }
}
