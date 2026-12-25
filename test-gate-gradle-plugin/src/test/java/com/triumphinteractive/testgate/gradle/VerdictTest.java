package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * In a gate run the tests do not fail the build: {@code testGateVerify} reads their reports and does. A build in which
 * that task is disabled or skipped must not be green.
 */
class VerdictTest {

    private static final String VERIFY = "testGateVerify";
    private static final String NO_VERDICT = "The test gate ran :test for testGateVerify, but that task did not run: "
            + "it is disabled, or a condition skipped it.";

    @TempDir
    Path directory;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "onlyIf { false } | true | false | true",
            "onlyIf { false } | false | true | true",
            "enabled = false | true | true | true",
            "enabled = false | false | false | true",
            // Also if every test is green: only a part of the tests may have run, and nothing says that it sufficed.
            "onlyIf { false } | true | false | false",
            "enabled = false | false | true | false"})
    void buildFailsIfTheTestsOfTheGateRanAndTheVerdictDidNot(String script, boolean configurationCache,
            boolean continues, boolean red) {
        TestProject project = TestProject.java(directory, "tasks.named('testGateVerify') { " + script + " }");
        if (!configurationCache) {
            project.withoutConfigurationCache();
        }
        if (red) {
            project.test("test", "BetaTest", "throw new AssertionError(\"red\");");
        }
        List<String> arguments = new ArrayList<>(List.of(VERIFY));
        if (continues) {
            arguments.add("--continue");
        }
        // The second build starts from the configuration cache, if there is one.
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(arguments.toArray(String[]::new));
            assertEquals(configurationCache && run == 1,
                    result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(SUCCESS, result.task(":test").getOutcome());
            assertEquals(SKIPPED, result.task(":testGateVerify").getOutcome());
            assertTrue(result.getOutput().contains(NO_VERDICT), result.getOutput());
            assertFalse(project.exists("build/test-gate/receipt.json"));
        }
    }

    /**
     * A plan with tests to run needs the verdict, whatever becomes of the tests: with a condition that skips them,
     * too, the build would be green and nothing would have run.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"true | onlyIf { false }", "false | enabled = false"})
    void buildFailsIfThePlanSelectedTestsAndNeitherTheyNorTheVerdictRan(boolean configurationCache, String script)
            throws java.io.IOException {
        TestProject project = TestProject.java(directory, """
                test { %1$s }
                tasks.named('testGateVerify') { %1$s }
                """.formatted(script));
        if (!configurationCache) {
            project.withoutConfigurationCache();
        }
        for (int run = 0; run < 2; run++) {
            BuildResult result = project.fail(VERIFY, "-PtestGateForceFull=true");
            assertEquals(configurationCache && run == 1,
                    result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(SKIPPED, result.task(":test").getOutcome());
            assertEquals(SKIPPED, result.task(":testGateVerify").getOutcome());
            assertTrue(result.getOutput().contains("testGatePlan selected tests for testGateVerify, but that task did "
                    + "not run: it is disabled, or a condition skipped it."), result.getOutput());
            assertFalse(project.exists("build/test-gate/receipt.json"));
        }

        // A plan alone is a preview, and a plan without tests asks for nothing.
        BuildResult preview = project.run("testGatePlan");
        assertFalse(preview.getOutput().contains("did not run"), preview.getOutput());
        project.plan(java.util.Map.of());
        BuildResult nothing = project.run(VERIFY);
        assertFalse(nothing.getOutput().contains("did not run"), nothing.getOutput());
    }

    /** Nothing ran, so nothing is missing. */
    @Test
    void aDryRunOrABuildWithoutTestsOfTheGateIsLeftAlone() {
        TestProject project = TestProject.java(directory, "tasks.named('testGateVerify') { enabled = false }");
        project.test("test", "BetaTest", "throw new AssertionError(\"red\");");
        BuildResult dry = project.run(VERIFY, "--dry-run");
        assertTrue(dry.getOutput().contains(":testGateVerify SKIPPED"), dry.getOutput());

        // The plan gives the task nothing to do.
        project.plan(java.util.Map.of());
        BuildResult nothing = project.run(VERIFY);
        assertEquals(SKIPPED, nothing.task(":test").getOutcome());
        assertFalse(nothing.getOutput().contains("did not run"), nothing.getOutput());

        // Without the gate the tests fail the build themselves.
        BuildResult plain = project.fail("test");
        assertFalse(plain.getOutput().contains(NO_VERDICT), plain.getOutput());
        assertTrue(plain.getOutput().contains("There were failing tests"), plain.getOutput());
    }

    /** A task that failed has made the build red already. */
    @Test
    void afterAFailedTaskTheMissingVerdictIsNoNews() {
        TestProject project = TestProject.java(directory, """
                def broken = tasks.register('broken') { mustRunAfter 'test'; doLast { throw new GradleException('broken') } }
                tasks.named('testGateVerify') { dependsOn broken }
                """);
        BuildResult result = project.fail(VERIFY, "--continue");
        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("> broken"), result.getOutput());
        assertFalse(project.exists("build/test-gate/receipt.json"));
    }
}
