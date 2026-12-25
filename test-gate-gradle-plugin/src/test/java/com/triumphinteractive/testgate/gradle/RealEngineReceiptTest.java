package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code testGateCheckReceipt} with the published plugin and the real engine: the receipt and the plan are those that
 * the engine wrote, and the verdicts are those of its {@code check-receipt}.
 */
class RealEngineReceiptTest {

    private static final String CIRCLE = "src/main/java/com/example/shapes/Circle.java";
    private static final String VERIFY = "testGateVerify";
    private static final String CHECK = "testGateCheckReceipt";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String RECEIPT = "build/test-gate/receipt.json";
    private static final String SELECTION = "build/test-gate/selection.json";

    @TempDir
    Path directory;

    private TestProject fixture() throws Exception {
        return fixture("");
    }

    private TestProject fixture(String script) throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        return fixture.fixture(script);
    }

    static String head(Path repository) throws Exception {
        Process git = new ProcessBuilder("git", "rev-parse", "HEAD").directory(repository.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String id = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, git.waitFor());
        return id;
    }

    /** The reasons of a failed check: what the task says after the line that names the command. */
    private static String refused(TestProject project, String... options) {
        String[] arguments = new String[options.length + 1];
        arguments[0] = CHECK;
        System.arraycopy(options, 0, arguments, 1, options.length);
        BuildResult result = project.fail(arguments);
        String output = result.getOutput();
        assertEquals(List.of(":" + CHECK), result.getTasks().stream().map(BuildTask::getPath).toList(), output);
        assertTrue(output.contains("The test gate failed (check-receipt):"), output);
        return output.substring(output.indexOf("The test gate failed (check-receipt):"),
                output.indexOf("* Try:"));
    }

    @Test
    void acceptsTheReceiptOfARunAndSaysWhatIsWrongWithAnother() throws Exception {
        TestProject project = fixture();
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertTrue(project.passed());
        String head = head(project.directory);

        // What the engine added to its two files, and what the plugin has to leave alone when it reads them.
        assertEquals("", project.json(SELECTION).get("project"));
        assertFalse(project.json(SELECTION).containsKey("sourceFiles"));
        assertEquals(Map.of(), project.json(SELECTION).get("localFiles"));
        assertEquals("sha256", project.json(SELECTION).get("seal"));
        assertEquals(List.of(), project.json(SELECTION).get("ignoredChanges"));
        assertEquals("", project.json(RECEIPT).get("project"));
        String inventory = (String) project.json(SELECTION).get("sourceFilesSha256");
        assertTrue(inventory.matches("[0-9a-f]{64}"));
        assertEquals(inventory, project.json(RECEIPT).get("sourceFilesSha256"));

        // Twice from the configuration cache, and nothing but the task itself.
        String receipt = project.read(RECEIPT);
        for (BuildResult accepted : List.of(project.runTwice(CHECK), project.run(CHECK))) {
            assertEquals(List.of(":" + CHECK), accepted.getTasks().stream().map(BuildTask::getPath).toList());
            assertTrue(accepted.getOutput().contains("Receipt accepted: PASSED, mode authoritative, commit " + head
                    + ", decision SCOPED, seal sha256"), accepted.getOutput());
            // A seal without a key is a digest, and the engine says so.
            assertTrue(accepted.getOutput().contains("Note: "), accepted.getOutput());
        }
        assertEquals(receipt, project.read(RECEIPT));
        assertTrue(project.run(CHECK, "--commit", head.toUpperCase()).getOutput().contains("Receipt accepted: "));

        assertTrue(refused(project, "--require-hmac").contains("RECEIPT_NOT_KEYED: "));
        assertTrue(refused(project, "--commit", "0123456789abcdef0123456789abcdef01234567")
                .contains("RECEIPT_COMMIT: "));
        assertTrue(refused(project, "--accept-mode", "preflight").contains("RECEIPT_MODE: "));
        // One line for each problem.
        String both = refused(project, "--require-hmac", "--accept-mode", "shadow");
        assertTrue(both.contains("RECEIPT_NOT_KEYED: ") && both.contains("RECEIPT_MODE: "), both);
        assertTrue(both.contains("The receipt that was checked: " + project.directory.resolve(RECEIPT).toFile()), both);

        // A file that is no receipt, and no file at all: the second one is refused by the plugin.
        project.write("release/broken.json", "not a receipt");
        assertTrue(refused(project, "--receipt", "release/broken.json").contains("RECEIPT_UNREADABLE: "));
        project.write("release/baseline.json", project.read(".test-gate/baseline/receipt.json"));
        assertTrue(refused(project, "--receipt", "release/baseline.json").contains("RECEIPT_TYPE: "));
        String missing = project.fail(CHECK, "--receipt", "release/none.json").getOutput();
        assertTrue(missing.contains("There is no receipt at " + project.directory.resolve("release/none.json").toFile()),
                missing);

        // The receipt belongs to one plan. A plan that was made later is another one.
        project.write("release/receipt.json", receipt);
        project.write("release/selection.json", project.read(SELECTION));
        project.run("testGatePlan");
        String mismatch = refused(project, "--receipt", "release/receipt.json");
        assertTrue(mismatch.contains("PLAN_MISMATCH: " + project.directory.resolve(SELECTION)), mismatch);
        assertFalse(mismatch.contains("selection-"), mismatch);
        assertTrue(project.run(CHECK, "--receipt", "release/receipt.json", "--selection", "release/selection.json")
                .getOutput().contains("Receipt accepted: "));

        // A run with an uncommitted change is accepted only on request.
        String circle = project.read(CIRCLE);
        project.write(CIRCLE, circle.replaceFirst("(?m)^}\\s*\\z", "\n    static int added() {\n        return 1;\n"
                + "    }\n}\n"));
        project.run(VERIFY);
        assertTrue(project.passed());
        assertEquals(true, project.json(RECEIPT).get("dirty"));
        assertTrue(refused(project).contains("RECEIPT_DIRTY: "));
        assertTrue(project.runTwice(CHECK, "--allow-dirty").getOutput().contains("Receipt accepted: PASSED"));

        // A run that failed leaves a receipt that says so.
        project.write(CIRCLE, circle.replace("Math.PI", "3.0"));
        project.fail(VERIFY);
        assertTrue(refused(project, "--allow-dirty").contains("RECEIPT_NOT_PASSED: "));
    }

    /** With the key in the environment of the run and of the check, the seal is one that only its holder can make. */
    @Test
    void acceptsAKeyedSealWhereOneIsRequired() throws Exception {
        TestProject project = fixture();
        project.environment("TEST_GATE_SEAL_KEY", "a key of this test");
        project.run(MERGE, COLLECT);
        project.run(VERIFY);

        BuildResult accepted = project.runTwice(CHECK, "--require-hmac");

        assertTrue(accepted.getOutput().contains("decision SCOPED, seal hmac-sha256"), accepted.getOutput());
        assertTrue(((String) project.json(SELECTION).get("seal")).matches("hmac-sha256 [0-9a-f]{64}"));
        assertFalse(accepted.getOutput().contains("a key of this test"), accepted.getOutput());
    }

    @Test
    void aDifferentSealAtVerificationRefusesTheRun() throws Exception {
        TestProject project = fixture("""
                // Replay the plugin's actual request. Only this engine process has a key.
                tasks.register('verifyWithKey', JavaExec) {
                    classpath = configurations.testGateTools
                    mainClass = 'com.triumphinteractive.testgate.core.cli.Main'
                    args 'verify', '--request', file('build/tmp/testGateVerify/request.json').absolutePath
                    environment 'TEST_GATE_SEAL_KEY', 'synthetic key of replay'
                }
                """);
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertTrue(project.passed());
        for (int i = 0; i < 2; i++) {
            String failure = project.fail("verifyWithKey").getOutput();
            assertTrue(failure.contains("SEAL_CHANGED: The tests were selected with no seal key"), failure);
            assertFalse(project.passed());
            assertEquals(i > 0, failure.contains("Reusing configuration cache."), failure);
        }
    }

    /**
     * The projects of one build share the commit and the working tree, so only the receipt itself says which project
     * it is about. The receipt of another project is refused, also with its own plan.
     */
    @Test
    void refusesTheReceiptOfAnotherProjectOfTheBuild() throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'two'
                include 'a', 'b'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write(".gitignore", "build/\n.gradle/\n");
        for (String name : List.of("a", "b")) {
            project.write(name + "/build.gradle", """
                    plugins {
                        id 'java-library'
                        id 'com.triumphinteractive.test-gate' version '%s'
                    }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                    repositories { %s; mavenCentral() }
                    """.formatted(TestProject.VERSION, repository) + TestProject.JUNIT);
            project.write(name + "/src/main/java/demo/" + name + "/Word.java", """
                    package demo.%s;
                    public class Word {
                        public String say() { return "%s"; }
                    }
                    """.formatted(name, name));
            project.write(name + "/src/test/java/demo/" + name + "/WordTest.java", """
                    package demo.%1$s;
                    class WordTest {
                        @org.junit.jupiter.api.Test
                        void says() { org.junit.jupiter.api.Assertions.assertEquals("%1$s", new Word().say()); }
                    }
                    """.formatted(name));
        }
        RealEngineClassPathTest.commit(directory);

        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertEquals("a", project.json("a/" + RECEIPT).get("project"));
        assertEquals("b", project.json("b/" + SELECTION).get("project"));

        BuildResult own = project.runTwice(CHECK);
        assertEquals(2, own.getOutput().split("Receipt accepted: PASSED", -1).length - 1, own.getOutput());

        String other = project.fail(":a:" + CHECK, "--receipt", "../b/" + RECEIPT, "--selection", "../b/" + SELECTION)
                .getOutput();
        assertTrue(other.contains("RECEIPT_PROJECT: "), other);
        // The receipt of one project with the plan of the other one is no pair at all.
        String mixed = project.fail(":a:" + CHECK, "--selection", "../b/" + SELECTION).getOutput();
        assertTrue(mixed.contains("PLAN_MISMATCH: "), mixed);
    }
}
