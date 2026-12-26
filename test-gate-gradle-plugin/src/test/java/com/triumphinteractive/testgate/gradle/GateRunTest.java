package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
            "test { include '**/Beta*' }"})
    void userSettingsThatHideASelectedTestFailTheGate(String script) {
        TestProject project = TestProject.java(directory, script);
        project.plan(Map.of(":test", List.of("demo.AlphaTest", "demo.BetaTest")));
        BuildResult result = project.fail("testGateVerify");
        assertTrue(result.getOutput().contains("not executed: demo.AlphaTest"), result.getOutput());
        assertFalse(project.reports("test").contains("demo.AlphaTest"));
        assertFalse(project.passed());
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
        assertTrue(result.getOutput().contains("--tests, or testNameIncludePatterns in a build script, does not "
                + "work together with the test gate: :test would run only [*AlphaTest]"), result.getOutput());
        assertNull(result.task(":compileJava"));
        assertFalse(project.passed());

        project.run("test", "--tests", "*AlphaTest");
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
    }

    /** The option belongs to the task that it follows. A test task outside of the gate is none of its business. */
    @ParameterizedTest
    @ValueSource(strings = {"--tests,*BetaTest", "--test-dry-run"})
    void optionsOfATestTaskOutsideOfTheGateAreLeftAlone(String option) {
        TestProject project = TestProject.java(directory, """
                tasks.register('smoke', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                }
                testGate.testTasks = ['test']
                """);
        List<String> smoke = new java.util.ArrayList<>(List.of("smoke"));
        smoke.addAll(List.of(option.split(",")));

        List<String> gate = new java.util.ArrayList<>(List.of("testGateVerify"));
        gate.addAll(smoke);
        project.run(gate.toArray(String[]::new));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
        if (option.startsWith("--tests")) {
            assertEquals(Set.of("demo.BetaTest"), project.reports("smoke"));
        }
        assertTrue(project.passed());

        List<String> recording = new java.util.ArrayList<>(List.of("testGateMergeCoverage", "-PtestGateCollect=true"));
        recording.addAll(smoke);
        project.run(recording.toArray(String[]::new));
        assertTrue(project.exists(".test-gate/baseline/receipt.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"compileJava", "compileTestJava", "testGatePlan", "testGateGraph", "test"})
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
        assertTrue(project.passed());

        project.test("test", "BetaTest", "throw new AssertionError();");
        BuildResult result = project.fail("testGateVerify");
        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("failed: demo.BetaTest"), result.getOutput());
        // The reasons are the failure itself, not lines somewhere above it: an IDE and the end of a long log show
        // nothing else.
        int start = result.getOutput().indexOf("* What went wrong:");
        String failure = result.getOutput().substring(start);
        assertTrue(failure.contains("> The test gate failed (verify):"), failure);
        assertTrue(failure.contains("failed: demo.BetaTest"), failure);
        assertTrue(failure.contains("The receipt has the details: " + project.directory.resolve(RECEIPT)), failure);
        assertFalse(result.getOutput().substring(0, start).contains("failed: demo.BetaTest"), result.getOutput());
        assertFalse(project.passed());
    }

    /** Each hint stands only next to a problem that it helps with. */
    @Test
    void hintsAfterAFailureFitItsReasons() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        project.write("stub/exit-verify", "2");
        String explain = "Why a test was selected: testGateExplain";
        String clear = "When the cause is fixed: testGateClearKillSwitch --reason \"<cause and fix>\"";
        String missed = "TEST_FAILED: demo.BetaTest failed in :test.\n"
                + "MISSED_FAILURE: demo.BetaTest failed in :test, but the selector would not have chosen it.\n";

        assertHints(project, "TEST_FAILED: demo.BetaTest failed in :test.\n", List.of(explain), List.of(clear));
        assertHints(project, "TEST_NOT_EXECUTED: demo.BetaTest was selected for :test.\n", List.of(explain),
                List.of(clear));
        assertHints(project, "FEWER_TESTS: demo.BetaTest ran 1 tests.\nNEW_SKIP: demo.BetaTest skipped 'a' 1 times.\n",
                List.of(), List.of(explain, clear));
        // Nothing tripped the switch: tripOnMissedFailure is off.
        assertHints(project, missed, List.of(), List.of(explain, clear, "kill-switch"));

        project.write(".test-gate/killswitch.json", "{}");
        assertHints(project, missed, List.of("The kill-switch is active, so every run is a full run: "
                + project.directory.resolve(".test-gate/killswitch.json"), clear), List.of(explain));
        assertHints(project, missed + "TEST_FAILED: demo.BetaTest failed in :other.\n", List.of(clear, explain),
                List.of());
        // An active switch is no news in a run that missed nothing.
        assertHints(project, "TEST_FAILED: demo.BetaTest failed in :test.\n", List.of(explain),
                List.of(clear, "kill-switch"));
    }

    private static void assertHints(TestProject project, String problems, List<String> hints, List<String> none) {
        project.write("stub/stderr-verify", problems);
        String output = project.fail("testGateVerify").getOutput();
        String failure = output.substring(output.indexOf("* What went wrong:"));
        hints.forEach(hint -> assertTrue(failure.contains(hint), hint + "\n" + failure));
        none.forEach(hint -> assertFalse(failure.contains(hint), hint + "\n" + failure));
    }

    @Test
    void failedPlanStopsTheTests() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        project.write("stub/exit-plan", "3");
        BuildResult result = project.fail("testGateVerify", "--continue");
        // What the engine said comes first. Configuration mistakes end like this, too.
        assertTrue(result.getOutput().contains("> scripted failure"), result.getOutput());
        assertTrue(result.getOutput().contains("ended with exit code 3 (plan)"), result.getOutput());
        assertNull(result.task(":testGateVerify"));
        assertEquals(Set.of(), project.reports("test"));
        assertFalse(project.exists("build/test-gate/selection.json"));
        assertFalse(project.passed());
    }

    /** Exit code 4: the engine names the option and what is wrong with it. That line is the failure. */
    @Test
    void configurationErrorOfTheEngineIsTheFailure() {
        TestProject project = TestProject.java(directory, "");
        project.write("stub/exit-plan", "4");
        project.write("stub/stderr-plan", "Configuration error (policy.disabledRules): there is no rule 'X1'.\n");

        String output = project.fail("testGateVerify").getOutput();

        String failure = output.substring(output.indexOf("* What went wrong:"), output.indexOf("* Try:"));
        assertTrue(failure.contains("> Configuration error (policy.disabledRules): there is no rule 'X1'."), output);
        assertFalse(failure.contains("exit code"), output);
        assertFalse(project.passed());

        // Without a message there is nothing to show but the code.
        project.write("stub/stderr-plan", "");
        output = project.fail("testGateVerify").getOutput();
        assertTrue(output.contains("ended with exit code 4 (plan) and without a message"), output);
    }

    /** A release job reads the receipt. A run that fails before the gate has a say must not leave the old one. */
    @ParameterizedTest
    @ValueSource(strings = {"exclusion", "compiler", "resources", "dependencies"})
    void failedRunLeavesNoReceiptOfAnEarlierRun(String failure) {
        TestProject project = TestProject.java(directory, """
                def broken = layout.projectDirectory.file('broken').asFile
                processResources { doFirst { if (broken.exists()) { throw new GradleException('broken resources') } } }
                if (providers.gradleProperty('missing').isPresent()) {
                    dependencies { implementation 'com.example:does-not-exist:1' }
                }
                """);
        project.write("src/main/resources/a.txt", "a");
        // Twice: a failing build with the same arguments then starts from the configuration cache, which skips
        // everything that the plugin does while Gradle configures the build.
        project.runTwice("testGateVerify", "--continue", "--parallel");
        assertTrue(project.passed());

        BuildResult result = switch (failure) {
            case "exclusion" -> project.fail("testGateVerify", "-x", "compileJava");
            case "dependencies" -> project.fail("testGateVerify", "-Pmissing");
            default -> {
                if (failure.equals("compiler")) {
                    project.write("src/main/java/demo/Calculator.java", "package demo; class Calculator { broken }");
                } else {
                    project.write("broken", "");
                    project.write("src/main/resources/a.txt", "b");
                }
                BuildResult cached = project.fail("testGateVerify", "--continue", "--parallel");
                assertTrue(cached.getOutput().contains("Reusing configuration cache."), cached.getOutput());
                yield cached;
            }
        };
        assertNull(result.task(":testGatePlan"), result.getOutput());
        assertFalse(project.exists(RECEIPT), result.getOutput());
    }

    /** The files are where the tasks write them, so a build script that moves them changes nothing else. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void movedReceiptAndPlanAreTreatedLikeTheDefaultOnes(boolean configurationCache) {
        TestProject project = TestProject.java(directory, """
                testGateVerify.receiptFile = layout.buildDirectory.file('release/receipt.json')
                testGatePlan.selectionFile = layout.buildDirectory.file('release/selection.json')
                """);
        if (!configurationCache) {
            project.withoutConfigurationCache();
        }
        String receipt = "build/release/receipt.json";
        project.plan(Map.of(":test", List.of("demo.AlphaTest")));
        project.run("testGateVerify");
        project.run("testGateVerify");
        assertEquals("PASSED", project.json(receipt).get("outcome"));
        assertEquals(Set.of("demo.AlphaTest"), project.reports("test"));
        assertFalse(project.exists(RECEIPT));

        project.run("testGateCheckReceipt");
        assertEquals(project.directory.resolve(receipt), Path.of((String) project.request("check-receipt").get("receipt")));
        assertEquals(project.read("build/release/selection.json"), project.read("build/stub/checked-plan.json"));

        project.write("src/main/java/demo/Calculator.java", "package demo; class Calculator { broken }");
        BuildResult failed = project.fail("testGateVerify");
        assertEquals(configurationCache, failed.getOutput().contains("Reusing configuration cache."));
        assertNull(failed.task(":testGatePlan"), failed.getOutput());
        assertFalse(project.exists(receipt), failed.getOutput());
    }

    /** A dry run executes nothing, so it must not take the evidence of the last run away. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dryRunKeepsTheReceipt(boolean configurationCache) {
        TestProject project = TestProject.java(directory, "");
        if (!configurationCache) {
            project.withoutConfigurationCache();
        }
        project.run("testGateVerify");
        String receipt = project.read(RECEIPT);

        BuildResult result = project.run("testGateVerify", "--dry-run");

        assertTrue(result.getOutput().contains(":testGateVerify SKIPPED"), result.getOutput());
        assertEquals(receipt, project.read(RECEIPT));
        // The real run after it starts as always.
        project.write("stub/exit-plan", "3");
        project.fail("testGateVerify");
        assertFalse(project.exists(RECEIPT));
    }

    @Test
    void planAloneIsAPreview() {
        TestProject project = TestProject.java(directory, "");
        project.run("testGateVerify");
        String receipt = project.read(RECEIPT);
        project.plan(Map.of(":test", List.of("demo.BetaTest")));
        project.runTwice("testGatePlan");
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertEquals(receipt, project.read(RECEIPT));
        assertEquals(Set.of("demo.AlphaTest", "demo.BetaTest"), project.reports("test"));
        assertTrue(project.exists("build/test-gate/executions/test.txt"));

        // A run still starts without anything of the last one.
        project.run("testGateVerify");
        assertEquals(Set.of("demo.BetaTest"), project.reports("test"));
        assertNotEquals(receipt, project.read(RECEIPT));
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
        assertFalse(project.passed());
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
            "testGate.testTasks = ['nope'] -> names 'nope', which is not a Test task",
            "testGate.mode = 'fast' -> testGate.mode is 'fast'",
            "testGate.policy.ignored = ['docs/'] -> testGate.policy.ignored has the glob 'docs/'",
            "testGate.policy.alwaysFullRun.paths('src/[ab]/**') "
                    + "-> testGate.policy.alwaysFullRun.paths has the glob 'src/[ab]/**'",
            "testGate.policy.sourceReadingTests = ['demo.AlphaTest': ['../x.sql']] "
                    + "-> testGate.policy.sourceReadingTests has the glob '../x.sql', which has the path segment '..'",
            "testGate.policy.alwaysFullRun.paths('src/./main/**') "
                    + "-> testGate.policy.alwaysFullRun.paths has the glob 'src/./main/**', which has the path "
                    + "segment '.'",
            "testGate.policy.sourceReadingTests = ['demo.AlphaTes': ['x.sql']] "
                    + "-> testGate.policy.sourceReadingTests names demo.AlphaTes",
            "testGate.policy.canaries = ['demo.AlphaTest', 'demo.Missing'] "
                    + "-> testGate.policy.canaries names demo.Missing"})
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
        assertFalse(project.passed());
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
