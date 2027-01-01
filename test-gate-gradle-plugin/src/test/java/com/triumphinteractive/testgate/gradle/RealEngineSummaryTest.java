package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * End-to-end check of the Markdown report ({@code build/test-gate/summary.md}) and {@code GITHUB_STEP_SUMMARY} with
 * the published plugin, real engine, and Configuration Cache reuse.
 */
class RealEngineSummaryTest {

    private static final String SUMMARY = "build/test-gate/summary.md";

    @TempDir
    Path directory;

    @Test
    void childBuildsDoNotInheritTheJobSummary() {
        Map<String, String> parent = Map.of("GITHUB_STEP_SUMMARY", "/job.md", "CI", "true");
        assertEquals(Map.of("CI", "true"), TestProject.childEnvironment(parent));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void compilerFailureBeforePlanningRemovesThePreviousPassedSummary(boolean configurationCache) throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }");
        if (!configurationCache) {
            project.withoutConfigurationCache();
        }
        RealEngineClassPathTest.commit(directory);
        project.run("testGateVerify");
        assertTrue(project.read(SUMMARY).contains("Triumph Test Gate: PASSED"));

        project.write(RealEngineResultsTest.WORD, "package demo; class Word { broken }");
        BuildResult failed = project.fail("testGateVerify");
        assertEquals(configurationCache, failed.getOutput().contains("Reusing configuration cache."), failed.getOutput());
        assertEquals(FAILED, failed.task(":compileJava").getOutcome());
        assertNull(failed.task(":testGatePlan"));
        assertFalse(project.exists(SUMMARY));
    }

    @Test
    void planPreviewAndVerifyWriteMarkdownAndStepSummaryWithoutInvalidatingConfigurationCache() throws Exception {
        Path projectDir = Files.createDirectory(directory.resolve("app"));
        TestProject project = RealEngineResultsTest.project(projectDir, "", """
                tasks.withType(Test).configureEach { useJUnitPlatform() }
                """);
        project.write(RealEngineResultsTest.WORD_TEST, """
                package demo;
                class WordTest {
                    @org.junit.jupiter.api.Test
                    void says() {
                        org.junit.jupiter.api.Assertions.assertEquals("word", new Word().say());
                    }
                }
                """);
        RealEngineClassPathTest.commit(projectDir);
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");

        // Edit Word and WordTest (under default enforceAppendOnlyTestEdits = false -> SCOPED + edited-test warning).
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("word"));
        project.write(RealEngineResultsTest.WORD_TEST, """
                package demo;
                class WordTest {
                    @org.junit.jupiter.api.Test
                    void says() {
                        org.junit.jupiter.api.Assertions.assertEquals(4, new Word().say().length());
                    }
                }
                """);

        Path firstStepSummary = directory.resolve("step-summary-1.md");
        project.environment("GITHUB_STEP_SUMMARY", firstStepSummary.toString());

        // Standalone testGatePlan preview writes summary.md and appends once to GITHUB_STEP_SUMMARY.
        project.run("testGatePlan");
        String planMd = project.read(SUMMARY);
        assertTrue(planMd.contains("### Triumph Test Gate: SCOPED (plan, authoritative)"), planMd);
        assertTrue(planMd.contains("| `:test` | 1 | 2 | 50.0% |"), planMd);
        assertTrue(planMd.contains("**Edited test warning:** 1 existing test file changed"), planMd);
        assertEquals(1, count(Files.readString(firstStepSummary), "### Triumph Test Gate:"),
                Files.readString(firstStepSummary));

        // testGateVerify writes the verdict once (not twice: plan does not append when verify is in the build).
        Path secondStepSummary = directory.resolve("step-summary-2.md");
        project.environment("GITHUB_STEP_SUMMARY", secondStepSummary.toString());
        project.run("testGateVerify");
        String verifyMd = project.read(SUMMARY);
        assertTrue(verifyMd.contains("### Triumph Test Gate: PASSED (SCOPED, authoritative)"), verifyMd);
        assertTrue(verifyMd.contains("| `:test` | 1 | 2 | 50.0% |"), verifyMd);
        assertTrue(verifyMd.contains("**Edited test warning:**"), verifyMd);
        String step2 = Files.readString(secondStepSummary);
        assertEquals(1, count(step2, "### Triumph Test Gate:"), step2);
        assertTrue(step2.contains("PASSED (SCOPED, authoritative)"), step2);

        // Changing GITHUB_STEP_SUMMARY on the next run must still reuse the Gradle Configuration Cache.
        Path thirdStepSummary = directory.resolve("step-summary-3.md");
        project.environment("GITHUB_STEP_SUMMARY", thirdStepSummary.toString());
        BuildResult cached = project.run("testGateVerify");
        assertTrue(cached.getOutput().contains("Reusing configuration cache."), cached.getOutput());
        assertEquals(1, count(Files.readString(thirdStepSummary), "### Triumph Test Gate:"),
                Files.readString(thirdStepSummary));

        // Shadow mode with a failing test writes FAILED + Shadow check to summary.md and GITHUB_STEP_SUMMARY.
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("broken"));
        Path fourthStepSummary = directory.resolve("step-summary-4.md");
        project.environment("GITHUB_STEP_SUMMARY", fourthStepSummary.toString());
        project.fail("testGateVerify", "-PtestGateMode=shadow");
        String shadowMd = project.read(SUMMARY);
        assertTrue(shadowMd.contains("### Triumph Test Gate: FAILED (FULL, shadow)"), shadowMd);
        assertTrue(shadowMd.contains("**Shadow check:**"), shadowMd);
        assertTrue(shadowMd.contains("would have missed nothing"), shadowMd);
        assertTrue(shadowMd.contains("`SHADOW_MODE`"), shadowMd);
        assertTrue(shadowMd.contains("`TEST_FAILED`"), shadowMd);
        assertEquals(1, count(Files.readString(fourthStepSummary), "### Triumph Test Gate:"),
                Files.readString(fourthStepSummary));
    }

    private static int count(String text, String needle) {
        int total = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            total++;
        }
        return total;
    }
}
