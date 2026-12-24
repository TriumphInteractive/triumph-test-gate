package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GateRunTest {

    private static final String RECEIPT = "build/test-gate/receipt.json";

    @TempDir
    Path directory;

    @Test
    void runsExactlyThePlannedTests() {
        TestProject project = TestProject.java(directory, "");
        project.write("src/test/java/demo/NestedTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                class NestedTest {
                    @Nested class Inner { @Test void works() { } }
                }
                """);
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.NestedTest")));

        BuildResult result = project.runTwice("testGateVerify", "--parallel");

        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertEquals(Set.of("demo.AlphaTest", "demo.NestedTest$Inner"), project.reports("test"));
        assertEquals(List.of(":test demo.AlphaTest", ":test demo.NestedTest"), project.json(RECEIPT).get("executed"));
        assertEquals(project.json("build/test-gate/selection.json").get("planId"),
                project.read("build/test-gate/executions/test.txt"));
    }

    @Test
    void plainTestRunIsUnaffectedAndNotUpToDateAfterAPartialRun() {
        TestProject project = TestProject.java(directory, "");
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        project.run("testGateVerify");
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));

        BuildResult plain = project.run("test");
        assertEquals(SUCCESS, plain.task(":test").getOutcome());
        assertNull(plain.task(":testGatePlan"));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
        assertEquals(UP_TO_DATE, project.run("test").task(":test").getOutcome());

        // The gate never trusts results of an earlier run, whatever the build cache or up-to-date checks say.
        assertEquals(SUCCESS, project.run("testGateVerify", "--build-cache").task(":test").getOutcome());
        assertEquals(SUCCESS, project.run("testGateVerify", "--build-cache").task(":test").getOutcome());
        assertEquals(SUCCESS, project.run("testGateVerify", "test", "--rerun").task(":test").getOutcome());
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
    }

    @Test
    void controlsEveryTestTaskAndSkipsThoseWithoutSelectedTests() {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite) { dependencies { implementation project() } }
                """);
        project.test("integrationTest", "FlowTest", "new Calculator();");
        BuildResult full = project.run("testGateVerify");
        assertEquals(SUCCESS, full.task(":integrationTest").getOutcome());
        assertEquals(Set.of("demo.FlowTest"), project.reports("integrationTest"));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));

        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        BuildResult scoped = project.run("testGateVerify");
        assertEquals(SKIPPED, scoped.task(":integrationTest").getOutcome());
        assertEquals(Set.of(), project.reports("integrationTest"), "reports of the full run must be gone");
        assertFalse(project.exists("build/test-gate/executions/integrationTest.txt"));
        assertEquals(List.of(":test demo.BetaTest"), project.json(RECEIPT).get("executed"));
    }

    @Test
    void leavesOutTasksThatTheUserDoesNotList() {
        TestProject project = TestProject.java(directory, """
                testing.suites.register('integrationTest', JvmTestSuite)
                testGate.testTasks = ['test']
                """);
        project.test("integrationTest", "FlowTest", "");
        BuildResult result = project.run("testGateVerify");
        assertNull(result.task(":integrationTest"));
        assertEquals(Set.of(":test"), ((Map<?, ?>) project.request("verify").get("junitXml")).keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "test { filter { excludeTestsMatching '*Alpha*' } }",
            "test { filter { includeTestsMatching '*Beta*' } }",
            "test { exclude '**/Alpha*' }",
            "test { include '**/Beta*' }",
            "test { enabled = false }",
            "test { onlyIf { false } }"})
    void userSettingsThatHideASelectedTestFailTheGate(String script) {
        TestProject project = TestProject.java(directory, script);
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.BetaTest")));
        BuildResult result = project.fail("testGateVerify");
        assertTrue(result.getOutput().contains("not executed: demo.AlphaTest"), result.getOutput());
        assertFalse(project.reports("test").contains("demo.AlphaTest"));
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void userFiltersAreNotWidened() {
        TestProject project = TestProject.java(directory, "test { filter { includeTestsMatching '*Beta*' } }");
        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        project.run("testGateVerify");
        assertEquals(Set.of("demo.BetaTest"), project.reports("test"));
    }

    @Test
    void rejectsTestsOption() {
        TestProject project = TestProject.java(directory, "");
        BuildResult result = project.fail("testGateVerify", "test", "--tests", "*AlphaTest");
        assertTrue(result.getOutput().contains("--tests does not work together with testGateVerify"),
                result.getOutput());
        assertNull(result.task(":test"));
        assertFalse(project.exists(RECEIPT));

        project.run("test", "--tests", "*AlphaTest");
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
    }

    @Test
    void excludedTestTaskFailsAndItsOldReportsAreDeleted() {
        TestProject project = TestProject.java(directory, "");
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        project.run("testGateVerify");
        assertTrue(project.exists(RECEIPT));

        BuildResult result = project.fail("testGateVerify", "-x", "test");
        assertNull(result.task(":test"));
        assertTrue(result.getOutput().contains("not executed: demo.AlphaTest"), result.getOutput());
        assertEquals(Set.of(), project.reports("test"));
        assertFalse(project.exists("build/test-gate/executions/test.txt"));
        assertFalse(project.exists(RECEIPT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"compileJava", "compileTestJava", "testGatePlan", "testGateGraph"})
    void rejectsExclusionOfTasksThatThePlanNeeds(String task) {
        BuildResult result = TestProject.java(directory, "").fail("testGateVerify", "-x", task);
        assertTrue(result.getOutput().contains("The test gate needs :" + task + ", which -x excludes."),
                result.getOutput());
    }

    @Test
    void allowsExclusionOfUnrelatedTasks() {
        TestProject.java(directory, "").run("testGateVerify", "-x", "jar");
    }

    @Test
    void failingTestFailsVerificationEvenIfTheUserIgnoresFailures() {
        TestProject project = TestProject.java(directory, "test { ignoreFailures = true }");
        project.run("testGateVerify");
        assertTrue(project.exists(RECEIPT));

        project.test("test", "BetaTest", "throw new AssertionError();");
        BuildResult result = project.fail("testGateVerify");
        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("failed: demo.BetaTest"), result.getOutput());
        assertTrue(result.getOutput().contains("The test gate failed (verify)"), result.getOutput());
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void failedPlanStopsTheTests() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        project.write("stub/exit-plan", "3");
        BuildResult result = project.fail("testGateVerify", "--continue");
        assertTrue(result.getOutput().contains("engine broke down (plan, exit code 3)"), result.getOutput());
        assertNull(result.task(":testGateVerify"));
        assertEquals(Set.of(), project.reports("test"));
        assertFalse(project.exists("build/test-gate/selection.json"));
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void retriesStayWithinTheSelection() {
        TestProject project = new TestProject(directory);
        project.build("""
                id 'java'
                id 'com.triumphinteractive.test-gate'
                id 'org.gradle.test-retry' version '1.6.6'
                """, TestProject.JUNIT + "test { retry { maxRetries = 2 } }");
        project.test("test", "AlphaTest", "");
        project.test("test", "BetaTest", """
                java.nio.file.Path file = java.nio.file.Path.of("attempts.txt");
                java.nio.file.Files.writeString(file, "x", java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
                throw new AssertionError();
                """);
        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        BuildResult result = project.fail("testGateVerify");
        assertTrue(result.getOutput().contains("failed: demo.BetaTest"), result.getOutput());
        assertEquals("xxx", project.read("attempts.txt"));
        assertEquals(Set.of("demo.BetaTest"), project.reports("test"));
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void coexistsWithForksAndTheJacocoPlugin() {
        TestProject project = new TestProject(directory);
        project.build("id 'java'\nid 'com.triumphinteractive.test-gate'\nid 'jacoco'",
                TestProject.JUNIT + "test { forkEvery = 1; maxParallelForks = 2 }");
        project.test("test", "AlphaTest", "");
        project.test("test", "BetaTest", "");
        project.test("test", "GammaTest", "");
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.GammaTest")));
        project.run("testGateVerify");
        assertEquals(Set.of("demo.AlphaTest", "demo.GammaTest"), project.reports("test"));
        assertTrue(project.exists("build/jacoco/test.exec"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "test { reports.junitXml.required = false } -> ok",
            "test { useJUnit() } -> supports only the JUnit Platform",
            "test { dryRun = true } -> is a dry run",
            "test { testDefinitionDirs.from('src/test/features') } -> does not support tests that are not classes",
            "tasks.register('copy', Test) { reports.junitXml.outputLocation = file('build/test-results/test') } "
                    + "-> write their reports to",
            "testGate.testTasks = ['nope'] -> names 'nope', which is not a Test task",
            "testGate.mode = 'fast' -> testGate.mode is 'fast'"})
    void handlesSettingsThatWouldMakeThePlanMeaningless(String scenario) {
        String[] parts = scenario.split(" -> ");
        TestProject project = TestProject.java(directory, parts[0]);
        project.write("src/test/features/a.feature", "x");
        if (parts[1].equals("ok")) {
            project.run("testGateVerify");
            assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
            return;
        }
        BuildResult result = project.fail("testGateVerify");
        assertTrue(result.getOutput().contains(parts[1]), result.getOutput());
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void passesTheSealKeyToTheEngineOnlyThroughTheEnvironment() {
        TestProject project = TestProject.java(directory, "").environment("TEST_GATE_SEAL_KEY", "secret-key-value");
        BuildResult result = project.run("testGateVerify", "--info");
        assertEquals(true, project.json(RECEIPT).get("sealKey"));
        assertFalse(result.getOutput().contains("secret-key-value"));
        assertFalse(project.read("build/stub/verify.json").contains("secret-key-value"));
    }
}
