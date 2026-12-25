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
import java.util.Map;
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
        String skipped = "A condition skipped :lib:" + task + (included ? " (of another build)" : "") + ", and ";
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(VERIFY, "-Pskip");
            assertEquals(run == 1, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertUsed(result, skipped, task);
            assertTrue(result.getOutput().contains(" testGatePlan cannot go on: the test gate cannot compare or test "
                    + "class files, resources, or archives that may be older than their sources. Let the task run, or "
                    + "delete what it left."), result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
        BuildResult recording = project.fail(MERGE, COLLECT, "-Pskip");
        assertUsed(recording, skipped, task);
        assertTrue(recording.getOutput().contains(" testGatePrepareRecording cannot go on"), recording.getOutput());
        assertNull(recording.task(":test"), recording.getOutput());

        // The honest answer of the same change.
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("failed: demo.LibTest"), red.getOutput());
    }

    /** The message names what the skipped task left and who uses it: a task that reads it, or a class path. */
    private static void assertUsed(BuildResult result, String skipped, String task) {
        String output = result.getOutput();
        int start = output.indexOf(skipped);
        assertTrue(start >= 0, output);
        String use = output.substring(start + skipped.length(), output.indexOf('\n', start)).strip();
        String left = switch (task) {
            case "jar" -> "lib-1.0.jar";
            case "processResources" -> "resources";
            default -> "classes";
        };
        assertTrue(use.matches("(:.+ reads what it left from an earlier build|what it left from an earlier build is "
                + "on the class path of :test): \\S*" + left + "\\S*\\. .*"), use);
    }

    /**
     * A skipped task that left nothing has nothing old that could be tested: the run goes on, and says what the tests
     * say without the work of that task.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void skippedTaskThatLeftNothingDoesNotStopTheRun(boolean included) {
        TestProject project = withLibrary(included, "jar.onlyIf { false }");
        for (String[] arguments : new String[][] {{VERIFY, "-Pskip"}, {MERGE, COLLECT, "-Pskip"}}) {
            BuildResult result = project.fail(arguments);
            assertFalse(result.getOutput().contains("A condition skipped"), result.getOutput());
            assertEquals(SKIPPED, result.task(":lib:jar") == null ? SKIPPED : result.task(":lib:jar").getOutcome());
            // There is no archive of the library, so there is no library.
            assertTrue(result.getOutput().contains("LibTest"), result.getOutput());
            assertFalse(project.passed());
            assertFalse(project.exists(".test-gate/baseline/receipt.json"));
        }
    }

    /**
     * Ordinary tasks with a condition. A report that nobody reads is no input of the tests, wherever its task hangs.
     * Sources that a skipped generator left are compiled, and so are tested in the place of what the generator would
     * write now.
     */
    @Test
    void optionalTaskWhoseOutputNobodyReadsCanBeSkipped() {
        TestProject project = TestProject.java(directory, """
                def skip = providers.gradleProperty('skip').isPresent()
                def lint = tasks.register('lint') {
                    def report = layout.buildDirectory.file('reports/lint.txt')
                    outputs.file(report)
                    doLast { report.get().asFile.text = 'fine' }
                    onlyIf { !skip }
                }
                tasks.named('classes') { dependsOn lint }
                """);
        // Without the old report, and with it.
        for (int round = 0; round < 2; round++) {
            for (int run = 0; run < 2; run++) {
                BuildResult result = project.run(VERIFY, "-Pskip");
                assertEquals(SKIPPED, result.task(":lint").getOutcome());
                assertTrue(project.passed());
            }
            project.run(MERGE, COLLECT, "-Pskip");
            assertTrue(project.exists(".test-gate/baseline/receipt.json"));
            project.run(VERIFY);
            assertTrue(project.exists("build/reports/lint.txt"));
        }
    }

    /**
     * A file that the manifest of a jar names is on the class path of the tests like the jar itself. So what a
     * skipped task left of such a file is used, although Gradle does not list the file.
     */
    @Test
    void skippedProducerOfAFileThatAManifestNamesStopsTheRun() throws IOException {
        TestProject project = TestProject.java(directory, """
                def skip = providers.gradleProperty('skip').isPresent()
                def makeSupport = tasks.register('makeSupport', Jar) {
                    destinationDirectory = layout.projectDirectory.dir('vendor')
                    archiveFileName = 'support.jar'
                    from 'contents'
                    onlyIf { !skip }
                }
                dependencies { testRuntimeOnly files('vendor/library.jar').builtBy(makeSupport) }
                """);
        ClassPathTest.archive(project, "vendor/library.jar", "support.jar", Map.of());
        project.write("contents/value.txt", "works");
        project.test("test", "AlphaTest", """
                try (java.io.InputStream in = getClass().getResourceAsStream("/value.txt")) {
                    org.junit.jupiter.api.Assertions.assertEquals("works", new String(in.readAllBytes()));
                }
                """);
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertTrue(project.passed());

        project.write("contents/value.txt", "broken");
        for (String[] arguments : new String[][] {{VERIFY, "-Pskip"}, {MERGE, COLLECT, "-Pskip"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().matches("(?s).*A condition skipped :makeSupport, and what it left from an "
                    + "earlier build is on the class path of :test: \\S*support\\.jar\\. "
                    + "testGate(Plan|PrepareRecording) cannot go on.*"), result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("failed: demo.AlphaTest"), red.getOutput());
    }

    @Test
    void skippedGeneratorStopsTheRunWhileItsOldSourcesAreCompiled() {
        TestProject project = TestProject.java(directory, """
                def skip = providers.gradleProperty('skip').isPresent()
                def word = providers.gradleProperty('word').getOrElse('one')
                def generate = tasks.register('generate') {
                    def target = layout.buildDirectory.file('generated/demo/Word.java')
                    inputs.property('word', word)
                    outputs.dir(layout.buildDirectory.dir('generated'))
                    doLast {
                        target.get().asFile.parentFile.mkdirs()
                        target.get().asFile.text =
                                "package demo; public class Word { public static String text() { return \\"${word}\\"; } }"
                    }
                    onlyIf { !skip }
                }
                sourceSets.main.java.srcDir layout.buildDirectory.dir('generated')
                compileJava.dependsOn generate
                """);
        project.test("test", "WordTest", "org.junit.jupiter.api.Assertions.assertEquals(\"one\", Word.text());");

        // Nothing is generated and nothing is left: the compiler says what that means.
        BuildResult none = project.fail(VERIFY, "-Pskip");
        assertFalse(none.getOutput().contains("A condition skipped"), none.getOutput());
        assertTrue(none.getOutput().contains("WordTest.java"), none.getOutput());

        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertTrue(project.passed());
        // The word is "two" now, and the old source still says "one".
        for (String[] arguments : new String[][] {{VERIFY, "-Pskip", "-Pword=two"}, {VERIFY, "-Pskip", "-Pword=two"},
                {MERGE, COLLECT, "-Pskip", "-Pword=two"}}) {
            BuildResult result = project.fail(arguments);
            assertTrue(result.getOutput().matches("(?s).*A condition skipped :generate, and :compileJava reads what it "
                    + "left from an earlier build: \\S*Word\\.java\\. testGate(Plan|PrepareRecording) cannot go on.*"),
                    result.getOutput());
            assertNull(result.task(":test"), result.getOutput());
            assertFalse(project.passed());
        }
        BuildResult red = project.fail(VERIFY, "-Pword=two");
        assertTrue(red.getOutput().contains("failed: demo.WordTest"), red.getOutput());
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
            assertTrue(result.getOutput().contains("A condition skipped :jar, and what it left from an earlier build "
                    + "is on the class path of :integrationTest: "), result.getOutput());
            assertNull(result.task(":integrationTest"), result.getOutput());
            assertFalse(project.passed());
        }
    }
}
