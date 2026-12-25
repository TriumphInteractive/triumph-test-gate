package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FROM_CACHE;
import static org.gradle.testkit.runner.TaskOutcome.NO_SOURCE;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The class path of a test task has what other projects and included builds make. A task there that a condition skips
 * leaves what an earlier build made, and the tests would pass against code that is gone.
 */
class ClassPathProducersTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String GREETING = "lib/src/main/java/lib/Greeting.java";

    @TempDir
    Path directory;

    /**
     * The gated project with a library that says "one", and a test that needs that word.
     *
     * @param included  whether the library is a build of its own, or a project of the same build
     * @param libScript what the build script of the library does with the property {@code skip}
     */
    private TestProject withLibrary(boolean included, String libScript) {
        TestProject project = TestProject.java(directory, included
                ? "dependencies { implementation 'com.example:lib:1.0' }"
                : "dependencies { implementation project(':lib') }");
        project.write("settings.gradle", "rootProject.name = 'sample'\n" + (included ? "includeBuild" : "include")
                + " 'lib'\n");
        if (included) {
            project.write("lib/settings.gradle", "rootProject.name = 'lib'\n");
        }
        project.write("lib/build.gradle", """
                plugins { id 'java-library' }
                group = 'com.example'
                version = '1.0'
                if (providers.gradleProperty('skip').isPresent()) {
                    %s
                }
                """.formatted(libScript));
        project.write(GREETING, greeting("one"));
        project.write("lib/src/main/resources/lib.txt", "one");
        project.test("test", "LibTest", "org.junit.jupiter.api.Assertions.assertEquals(\"one\", lib.Greeting.text());");
        return project;
    }

    private static String greeting(String word) {
        return "package lib;\npublic class Greeting { public static String text() { return \"" + word + "\"; } }\n";
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "false | compileJava.onlyIf { false } | compileJava",
            "false | compileJava.enabled = false | compileJava",
            "false | processResources.onlyIf { false } | processResources",
            "false | jar.onlyIf { false } | jar",
            "false | jar.enabled = false | jar",
            "true | compileJava.onlyIf { false } | compileJava",
            "true | jar.enabled = false | jar"})
    void skippedTaskOfAnotherProjectStopsTheRun(boolean included, String script, String task) {
        TestProject project = withLibrary(included, script);
        project.run(MERGE, COLLECT);
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
        project.run(VERIFY);
        assertTrue(project.passed());

        // What the tests need is gone now, and only the old archive still has it.
        project.write(GREETING, greeting("two"));
        project.write("lib/src/main/resources/lib.txt", "two");
        String skipped = "A condition skipped :lib:" + task + (included ? " (of another build)" : "") + ". ";
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(VERIFY, "-Pskip");
            assertEquals(run == 1, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertTrue(result.getOutput().contains(skipped + "testGatePlan cannot go on: the test gate cannot compare "
                    + "or test class files, resources, or archives that may be older than their sources."),
                    result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
        BuildResult recording = project.fail(MERGE, COLLECT, "-Pskip");
        assertTrue(recording.getOutput().contains(skipped + "testGatePrepareRecording cannot go on"),
                recording.getOutput());
        assertNull(recording.task(":test"), recording.getOutput());

        // The honest answer of the same change.
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("failed: demo.LibTest"), red.getOutput());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void taskOfAnotherProjectWithoutWorkIsFine(boolean included) throws IOException {
        TestProject project = withLibrary(included, "");
        Files.delete(directory.resolve("lib/src/main/resources/lib.txt"));
        // A task that leaves nothing behind can be skipped as it likes.
        project.append("lib/build.gradle", """
                def note = tasks.register('note') { onlyIf { false }; doLast { println 'noted' } }
                tasks.named('classes') { dependsOn note }
                """);
        String lib = ":lib:";
        project.run(VERIFY, "--build-cache");
        BuildResult again = project.run(VERIFY, "--build-cache");
        assertEquals(UP_TO_DATE, again.task(lib + "compileJava").getOutcome());
        assertEquals(NO_SOURCE, again.task(lib + "processResources").getOutcome());
        assertEquals(SKIPPED, again.task(lib + "note").getOutcome());
        assertTrue(project.passed());

        try (Stream<Path> files = Files.walk(directory.resolve("lib/build"))) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
        BuildResult cached = project.run(VERIFY, "--build-cache");
        assertEquals(FROM_CACHE, cached.task(lib + "compileJava").getOutcome());
        assertTrue(project.passed());
        project.run(MERGE, COLLECT, "--build-cache");
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void taskOfAnotherProjectMustNotBeExcludedOrIgnoreErrors(boolean included) {
        TestProject project = withLibrary(included, "compileJava.options.failOnError = false");
        String name = ":lib:compileJava" + (included ? " (of another build)" : "");
        for (List<String> arguments : List.of(List.of(VERIFY), List.of(MERGE, COLLECT))) {
            BuildResult excluded = project.fail(Stream.concat(arguments.stream(), Stream.of("-x", ":lib:compileJava"))
                    .toArray(String[]::new));
            assertTrue(excluded.getOutput().contains("The test gate needs " + name + ", which -x excludes."),
                    excluded.getOutput());
            BuildResult lenient = project.fail(Stream.concat(arguments.stream(), Stream.of("-Pskip"))
                    .toArray(String[]::new));
            assertTrue(lenient.getOutput().contains("The test gate needs " + name + " to fail if it cannot compile, "
                    + "but its failOnError is false."), lenient.getOutput());
            assertFalse(project.passed());
        }
    }

    /** The jar of the project itself, which a suite gets in the place of the class directories. */
    @ParameterizedTest
    @ValueSource(strings = {"jar.onlyIf { false }", "jar.enabled = false"})
    void skippedJarOfTheProjectStopsTheRun(String script) {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                if (providers.gradleProperty('skip').isPresent()) {
                    %s
                }
                """.formatted(script));
        project.test("integrationTest", "FlowTest", "new Calculator();");
        project.run(VERIFY);
        for (List<String> arguments : List.of(List.of(VERIFY, "-Pskip"), List.of(MERGE, COLLECT, "-Pskip"))) {
            BuildResult result = project.fail(arguments.toArray(String[]::new));
            assertTrue(result.getOutput().contains("A condition skipped :jar. "), result.getOutput());
            assertNull(result.task(":integrationTest"), result.getOutput());
            assertFalse(project.passed());
        }
    }
}
