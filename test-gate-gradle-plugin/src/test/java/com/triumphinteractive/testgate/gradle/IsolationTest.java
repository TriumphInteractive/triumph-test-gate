package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The plugin next to other builds, projects, and Gradle versions. */
class IsolationTest {

    private static final List<String> ARCHIVES =
            List.of("build/libs/sample.jar", "build/libs/sample.war", "build/libs/sample-plain.war");

    @TempDir
    Path directory;

    @Test
    void productionClassPathsAndArchivesAreIdentical() throws IOException {
        String script = TestProject.JUNIT + """
                dependencies { implementation 'org.apache.commons:commons-lang3:3.17.0' }
                tasks.withType(AbstractArchiveTask).configureEach {
                    preserveFileTimestamps = false
                    reproducibleFileOrder = true
                }
                tasks.register('printClassPaths') {
                    def paths = ['compileClasspath', 'runtimeClasspath', 'testCompileClasspath', 'testRuntimeClasspath']
                            .collectEntries { [it, configurations[it]] }
                    doLast { paths.each { name, files -> println "path ${name} ${files*.name}" } }
                }
                """;
        String[] tasks = {"assemble", "printClassPaths", "outgoingVariants"};
        TestProject without = TestProject.java(directory.resolve("without"), "");
        without.build("id 'war'", script);
        TestProject with = TestProject.java(directory.resolve("with"), "");
        with.build("id 'war'\nid 'com.triumphinteractive.test-gate.grails'", script);

        String expected = paths(without.withoutConfigurationCache().run(tasks));
        assertTrue(expected.contains("path runtimeClasspath [commons-lang3"), expected);
        assertEquals(expected, paths(with.withoutConfigurationCache().run(tasks)));
        with.run("testGateMergeCoverage", "-PtestGateCollect=true");
        assertEquals(expected, paths(with.run("assemble", "printClassPaths", "outgoingVariants",
                "-PtestGateCollect=true", "--rerun-tasks")));
        int compared = 0;
        for (String archive : ARCHIVES) {
            if (without.exists(archive)) {
                compared++;
                assertArrayEquals(Files.readAllBytes(without.directory.resolve(archive)),
                        Files.readAllBytes(with.directory.resolve(archive)), archive);
            }
            assertEquals(without.exists(archive), with.exists(archive));
        }
        assertTrue(compared > 0);
    }

    private static String paths(BuildResult result) {
        return String.join("\n", result.getOutput().lines()
                .filter(line -> line.startsWith("path ") || line.startsWith("Variant ")).toList());
    }

    /** 9.0.0 is the first release of the supported line. It does not run on Java 25. */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1"})
    void worksOnOlderGradleVersions(String version) {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = TestProject.java(directory, "").gradleVersion(version);
        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true");
        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        assertEquals(SUCCESS, project.runTwice("testGateVerify").task(":test").getOutcome());
        assertEquals(Set.of("demo.BetaTest"), project.reports("test"));
        assertEquals(version, ((Map<?, ?>) project.request("verify").get("toolchain")).get("gradle"));
        assertEquals(SUCCESS, project.runTwice("testGateCheckReceipt", "--accept-mode", "authoritative")
                .task(":testGateCheckReceipt").getOutcome());
        assertTrue(project.fail("testGateVerify", "test", "--tests", "*Beta*").getOutput()
                .contains("does not work together with the test gate: :test would run only [*Beta*]"));

        // The build service of the gate fails the build when it is closed, if the verdict is missing.
        project.append("build.gradle", "tasks.named('testGateVerify') { enabled = false }\n");
        assertTrue(project.fail("testGateVerify").getOutput()
                .contains("The test gate ran :test for testGateVerify, but that task did not run"));
    }

    @Test
    void gatesProjectsIndependentlyWithIsolatedProjects() {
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
            project.write(name + "/src/main/java/" + name + "/One.java", "package " + name + ";\npublic class One { }\n");
            project.write(name + "/src/test/java/" + name + "/OneTest.java", """
                    package %s;
                    class OneTest { @org.junit.jupiter.api.Test void works() { } }
                    """.formatted(name));
        }
        project.append("b/build.gradle", "dependencies { implementation project(':a') }\n");
        String isolated = "-Dorg.gradle.unsafe.isolated-projects=true";
        BuildResult result = project.runTwice("testGateVerify", "--parallel", isolated);
        assertEquals(SUCCESS, result.task(":a:testGateVerify").getOutcome());
        assertEquals(SUCCESS, result.task(":b:testGateVerify").getOutcome());
        // Gradle does not let a project look at the tasks of another one then, and the gate says what that means.
        assertEquals(2, result.getOutput().split("Isolated projects are on: the test gate cannot see the tasks of other "
                + "projects that build the class paths of the test tasks", -1).length - 1, result.getOutput());
        project.append("a/build.gradle", "compileJava.onlyIf { false }\n");
        assertEquals(SUCCESS, project.run(":b:testGateVerify", isolated).task(":b:testGateVerify").getOutcome());
        assertTrue(project.fail(":b:testGateVerify").getOutput().contains("A condition skipped :a:compileJava, and "));
        project.write("a/build.gradle", project.read("a/build.gradle").replace("compileJava.onlyIf { false }\n", ""));
        project.runTwice("testGateMergeCoverage", "-PtestGateCollect=true", "--parallel", isolated);
        assertTrue(project.exists("a/.test-gate/baseline/receipt.json"));
        assertFalse(project.exists(".test-gate"));
    }

    @Test
    void publishedPluginsResolveByTheirMarkers() throws IOException {
        TestProject project = TestProject.java(directory, "");
        String repository = Path.of(System.getProperty("testgate.mavenRepo")).toUri().toString();
        project.write("settings.gradle", """
                pluginManagement {
                    repositories { maven { url = uri('%s') } }
                }
                rootProject.name = 'sample'
                """.formatted(repository));
        String plugins = Stream.of("", ".spring-boot", ".grails")
                .map(suffix -> "\nid 'com.triumphinteractive.test-gate" + suffix + "' version '" + TestProject.VERSION + "'")
                .collect(Collectors.joining("", "id 'java'", ""));
        project.build(plugins, TestProject.JUNIT);
        BuildResult result = project.runner("testGateVerify").withPluginClasspath(List.of()).build();
        assertEquals(SUCCESS, result.task(":testGateVerify").getOutcome());
    }
}
