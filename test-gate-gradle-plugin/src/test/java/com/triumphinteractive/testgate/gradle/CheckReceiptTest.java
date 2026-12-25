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
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code testGateCheckReceipt}, with the stub engine: what it asks, and that it does nothing else. */
class CheckReceiptTest {

    private static final String TASK = ":testGateCheckReceipt";
    private static final String RECEIPT = "build/test-gate/receipt.json";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @TempDir
    Path directory;

    @Test
    void checksTheLastRunAndNothingElse() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        String receipt = project.read(RECEIPT);
        String selection = project.read(SELECTION);
        String run = project.read("build/test-gate/run.json");
        // Sources that no longer match the classes: a task that compiled would fail.
        project.write("src/main/java/demo/Calculator.java", "does not compile");

        // Twice from the configuration cache, and never up to date.
        List<BuildResult> results =
                List.of(project.runTwice("testGateCheckReceipt"), project.run("testGateCheckReceipt"));
        for (BuildResult result : results) {
            assertEquals(List.of(TASK), result.getTasks().stream().map(BuildTask::getPath).toList());
            assertEquals(TaskOutcome.SUCCESS, result.task(TASK).getOutcome());
            assertTrue(result.getOutput().contains("stub check: accepted"), result.getOutput());
        }

        String root = project.directory.toString().replace('\\', '/');
        Map<String, Object> request = project.request("check-receipt");
        assertEquals(root + "/" + RECEIPT, request.get("receipt"));
        assertEquals(selection, project.read("build/stub/checked-plan.json"));
        assertFalse(java.nio.file.Files.exists(Path.of((String) request.get("selection"))));
        assertEquals(false, request.get("requireSealed"));
        assertEquals(false, request.get("allowDirty"));
        assertEquals(null, request.get("head"));
        assertEquals(List.of("authoritative", "preflight"), request.get("modes"));
        assertEquals(project.request("verify").get("project"), request.get("project"));

        assertEquals(receipt, project.read(RECEIPT));
        assertEquals(selection, project.read(SELECTION));
        assertEquals(run, project.read("build/test-gate/run.json"));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
    }

    @Test
    void passesItsOptions() {
        TestProject project = TestProject.java(directory, "");
        project.write("release/receipt.json", "{\"outcome\": \"PASSED\"}");
        project.write("release/selection.json", "{\"selectedTests\":{\":releaseTest\":[],\":test\":[]}}");
        String root = project.directory.toString().replace('\\', '/');

        project.runTwice("testGateCheckReceipt", "--receipt", "release/receipt.json", "--selection",
                root + "/release/selection.json", "--require-hmac", "--commit", COMMIT.toUpperCase(), "--allow-dirty",
                "--accept-mode", "shadow", "--accept-mode", "authoritative");

        Map<String, Object> request = project.request("check-receipt");
        assertEquals(root + "/release/receipt.json", request.get("receipt"));
        assertEquals(project.read("release/selection.json"), project.read("build/stub/checked-plan.json"));
        assertEquals(true, request.get("requireSealed"));
        assertEquals(true, request.get("allowDirty"));
        assertEquals(COMMIT, request.get("head"));
        assertEquals(List.of("authoritative", "shadow"), request.get("modes"));
        // The project was never compiled, and the task did not change that.
        assertFalse(project.exists("build/classes"));
    }

    @Test
    void failsWithTheReasonsOfTheEngine() {
        TestProject project = TestProject.java(directory, "");
        project.write(RECEIPT, "{\"outcome\": \"FAILED\"}");
        project.write(SELECTION, "{}");

        String output = project.fail("testGateCheckReceipt").getOutput();

        String failure = output.substring(output.indexOf("* What went wrong:"));
        assertTrue(failure.contains("The test gate failed (check-receipt):"), output);
        assertTrue(failure.contains("RECEIPT_NOT_PASSED: The run did not pass: its outcome is FAILED."), output);
        assertTrue(failure.contains("The receipt that was checked: "
                + project.directory.resolve(RECEIPT).toFile()), output);
    }

    @Test
    void namesWhatIsMissingOrWrong() {
        TestProject project = TestProject.java(directory, "");

        String output = project.fail("testGateCheckReceipt").getOutput();
        assertTrue(output.contains("There is no receipt at " + project.directory.resolve(RECEIPT).toFile()
                + " (testGateVerify writes it)"), output);

        project.write(RECEIPT, "{\"outcome\": \"PASSED\"}");
        output = project.fail("testGateCheckReceipt").getOutput();
        assertTrue(output.contains("There is no plan at " + project.directory.resolve(SELECTION).toFile()
                + " (testGatePlan writes it)"), output);

        project.write(SELECTION, "{}");
        output = project.fail("testGateCheckReceipt", "--accept-mode", "fast").getOutput();
        assertTrue(output.contains("--accept-mode fast is not a mode of the test gate. "
                + "The modes are [authoritative, preflight, shadow]."), output);

        // What a release job passes when its variable is not set. Gradle refuses the empty value itself.
        output = project.fail("testGateCheckReceipt", "--commit", "").getOutput();
        assertTrue(output.contains("An empty argument was provided for command-line option '--commit'"), output);
        output = project.fail("testGateCheckReceipt", "--commit", " ").getOutput();
        assertTrue(output.contains("--commit is empty."), output);
        // The receipt has the full id. A short one or a name could mean another commit by the time of the release.
        for (String commit : List.of("0123abc", "main", "HEAD", COMMIT + "0")) {
            output = project.fail("testGateCheckReceipt", "--commit", commit).getOutput();
            assertTrue(output.contains("--commit must be the full id of a commit, 40 hexadecimal digits (64 in a "
                    + "repository with SHA-256), not '" + commit + "'."), output);
        }
        assertFalse(project.exists("build/stub/check-receipt.json"));
    }

    @Test
    void doesNotTurnTheGateOn() {
        TestProject project = TestProject.java(directory, "");
        project.write(RECEIPT, "{\"outcome\": \"PASSED\"}");
        project.write(SELECTION, "{\"selectedTests\":{\":test\":[]}}");
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));

        BuildResult result = project.runTwice("test", "testGateCheckReceipt");

        assertEquals(TaskOutcome.SUCCESS, result.task(TASK).getOutcome());
        assertEquals(null, result.task(":testGatePlan"));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
        assertEquals("{\"outcome\": \"PASSED\"}", project.read(RECEIPT));
    }

    @Test
    void checksTheReceiptOfTheRunInTheSameBuild() {
        TestProject project = TestProject.java(directory, "");

        // Named first, and still after the run: its receipt did not exist before.
        BuildResult result = project.runTwice("testGateCheckReceipt", "testGateVerify");

        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(":testGateVerify") < order.indexOf(TASK), order.toString());
        assertTrue(project.passed());
    }
}
