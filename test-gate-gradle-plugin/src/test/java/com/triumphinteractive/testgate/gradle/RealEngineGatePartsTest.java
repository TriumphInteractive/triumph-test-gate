package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.proof.ThrowawayGit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A gate run whose tests run in builds of several copies of a checkout, with the published plugin, the real engine, and
 * the real recorder. No test runs in the checkout that makes the plan and gives the verdict.
 */
class RealEngineGatePartsTest {

    private static final String START = "testGateStartParts";
    private static final String RUN_PART = "testGateRunPart";
    private static final String VERIFY_PARTS = "testGateVerifyParts";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String FULL = "-PtestGateForceFull=true";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String RECEIPT = "build/test-gate/receipt.json";
    private static final Pattern ID = Pattern.compile("-PtestGateRunId=(\\S+)");
    /** A second task with the classes of the first one. */
    private static final String AGAIN = """
            test { useJUnitPlatform() }
            tasks.register('againTest', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                useJUnitPlatform()
            }
            """;
    /** Does what a file outside of the commit says. Without the file it is green. */
    private static final String HOW_TEST = """
            package demo;
            import java.nio.file.Files;
            import java.nio.file.Path;
            class HowTest {
                @org.junit.jupiter.api.Test
                void ends() throws Exception {
                    Path file = Path.of("build/how");
                    String how = Files.exists(file) ? Files.readString(file) : "green";
                    if (how.equals("halt")) {
                        Runtime.getRuntime().halt(0);
                    }
                    org.junit.jupiter.api.Assertions.assertEquals("green", how);
                }
            }
            """;

    @TempDir
    Path temp;
    private Path directory;
    private Path run;
    private TestProject main;
    private String runId;

    @BeforeEach
    void realPath() throws IOException {
        directory = temp.toRealPath();
        run = directory.resolve("run");
    }

    /** A project with a baseline, in which an edit that is committed afterwards selects WordTest and not HowTest. */
    private void recorded(String script) throws Exception {
        recorded(script, HOW_TEST);
    }

    private void recorded(String script, String howTest) throws Exception {
        recorded(script, Map.of("src/test/java/demo/HowTest.java", howTest));
    }

    private void recorded(String script, Map<String, String> files) throws Exception {
        main = RealEngineSplitRecordingTest.project(directory, script);
        files.forEach(main::write);
        main.append(".gitignore", ".test-gate/\n");
        RealEngineClassPathTest.commit(main.directory);
        main.run("testGateMergeCoverage", COLLECT);
        main.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("wort"));
        ThrowawayGit.commitAll(main.directory, "edit");
    }

    private BuildResult start(String... more) {
        List<String> arguments = new ArrayList<>(List.of(START, "-PtestGateRun=" + run));
        arguments.addAll(List.of(more));
        BuildResult result = main.run(arguments.toArray(String[]::new));
        Matcher id = ID.matcher(result.getOutput());
        assertTrue(id.find(), result.getOutput());
        runId = id.group(1);
        return result;
    }

    /** A checkout that never had the baseline. */
    private TestProject checkout(String name) throws IOException {
        TestProject copy = RealEngineSplitRecordingTest.copy(main, directory.resolve(name));
        for (String file : List.of("coverage.json", "graph.json", "receipt.json")) {
            Files.delete(copy.directory.resolve(".test-gate/baseline/" + file));
        }
        return copy;
    }

    private String[] part(Map<String, Object> tests, String... more) throws IOException {
        Path file = directory.resolve("part.json");
        CanonicalJson.writeFile(file, Map.of("schemaVersion", 1, "recordingId", runId, "tests", tests));
        List<String> arguments = new ArrayList<>(List.of(RUN_PART, "-PtestGateRun=" + run, "-PtestGatePart=" + file));
        arguments.addAll(List.of(more));
        return arguments.toArray(String[]::new);
    }

    private String[] verify(String... more) {
        List<String> arguments = new ArrayList<>(List.of(VERIFY_PARTS, "-PtestGateRun=" + run,
                "-PtestGateRunId=" + runId));
        arguments.addAll(List.of(more));
        return arguments.toArray(String[]::new);
    }

    /** The state of each try. */
    private List<Object> states() throws IOException {
        List<Object> states = new ArrayList<>();
        try (Stream<Path> files = Files.list(run)) {
            for (Path file : files.filter(file -> file.getFileName().toString().startsWith("part-")).toList()) {
                states.add(CanonicalJson.readFile(file).get("state"));
            }
        }
        return states;
    }

    private void nothingHasRunIn(BuildResult result) {
        assertNull(result.task(":test"), result.getOutput());
        assertNull(result.task(":testGatePreparePart"), result.getOutput());
    }

    @Test
    void theVerdictOnTwoPartsOfAScopedRunIsTheOneOfOneBuild() throws Exception {
        recorded(AGAIN);
        nothingHasRunIn(start());
        assertEquals("SCOPED", main.json(SELECTION).get("decision"), main.read(SELECTION));
        TestProject one = checkout("one");
        TestProject two = checkout("deeper/down/two");

        BuildResult first = one.run(part(Map.of(":test", List.of("demo.WordTest"))));
        // Not one of the tests that the change cannot reach.
        assertEquals(Set.of("demo.WordTest"), one.reports("test"));
        assertEquals(SKIPPED, first.task(":againTest").getOutcome());
        assertFalse(one.exists(RECEIPT));
        String early = TestProject.failure(main.fail(verify()));
        assertTrue(early.contains("No part has these test classes of :againTest: demo.WordTest."), early);
        assertFalse(main.exists(RECEIPT));

        two.run(part(Map.of(":againTest", "*")));
        assertEquals(Set.of("demo.WordTest"), two.reports("againTest"));
        assertEquals(Set.of(), two.reports("test"));

        nothingHasRunIn(main.runTwice(verify()));
        assertTrue(main.passed());
        Map<String, Object> inParts = main.json(RECEIPT);
        assertEquals(2, ((List<?>) inParts.get("parts")).size());
        BuildResult checked = main.run("testGateCheckReceipt");
        assertTrue(checked.getOutput().contains("in 2 parts"), checked.getOutput());

        main.run("testGateVerify");
        assertEquals(main.json(RECEIPT).get("executed"), inParts.get("executed"));
    }

    /** The second build of a checkout starts from the configuration cache and gives the tasks other tests. */
    @Test
    void aFullRunNeedsEveryClassAndThePropertiesOfItsStart() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        start(FULL);
        TestProject one = checkout("one");
        one.run(part(Map.of(":test", List.of("demo.CountTest"))));
        assertEquals(Set.of("demo.CountTest"), one.reports("test"));
        BuildResult second = one.run(part(Map.of(":test", List.of("demo.HowTest", "demo.WordTest"))));
        assertTrue(second.getOutput().contains("Reusing configuration cache."), second.getOutput());
        assertEquals(Set.of("demo.HowTest", "demo.WordTest"), one.reports("test"));
        // Each start refers to the ones before it.
        assertEquals(List.of("FINISHED", "FINISHED"), states());

        String other = TestProject.failure(main.fail(verify()));
        assertTrue(other.contains("The plan of the run is not the one that this checkout makes now"), other);
        assertFalse(main.exists(RECEIPT));
        main.run(verify(FULL));
        assertTrue(main.passed());

        String id = runId;
        runId = "another";
        String wrong = TestProject.failure(main.fail(verify(FULL)));
        assertTrue(wrong.contains("Configuration error (testGateRunId)") && wrong.contains(id), wrong);
        assertFalse(main.exists(RECEIPT));
    }

    @Test
    void aFailedTestMakesThePartAndTheRunRedUntilARepeatPasses() throws Exception {
        recorded("test { useJUnitPlatform() }\n", HOW_TEST.replace("Path file", "new Word().say(); Path file"));
        start(FULL);
        TestProject one = checkout("one");
        one.run(part(Map.of(":test", List.of("demo.CountTest", "demo.WordTest"))));
        one.write("build/how", "red");
        BuildResult red = one.fail(part(Map.of(":test", List.of("demo.HowTest"))));
        assertEquals(SUCCESS, red.task(":test").getOutcome());
        assertEquals(FAILED, red.task(":" + RUN_PART).getOutcome());
        assertTrue(TestProject.failure(red).contains("TEST_FAILED: demo.HowTest failed in :test."), red.getOutput());
        assertEquals(List.of("FINISHED", "FINISHED"), states());

        String failure = TestProject.failure(main.fail(verify(FULL)));
        assertTrue(failure.contains("TEST_FAILED") && failure.contains("The receipt has the details"), failure);
        assertEquals("FAILED", main.json(RECEIPT).get("outcome"));
        main.fail("testGateCheckReceipt");

        one.write("build/how", "green");
        one.run(part(Map.of(":test", List.of("demo.HowTest"))));
        main.run(verify(FULL));
        assertTrue(main.passed());
        assertTrue(main.read(RECEIPT).contains("demo.HowTest of :test failed in part-"), main.read(RECEIPT));
    }

    @Test
    void aKilledTestJvmLeavesATryThatTheUserHasToName() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        start(FULL);
        TestProject one = checkout("one");
        one.write("build/how", "halt");
        one.fail(part(Map.of(":test", "*"), "--continue"));
        assertEquals(List.of("STARTED"), states());
        one.write("build/how", "green");
        one.run(part(Map.of(":test", "*")));

        String open = TestProject.failure(main.fail(verify(FULL)));
        Matcher option = Pattern.compile("-PtestGateUnfinished=part-[0-9a-f-]+").matcher(open);
        assertTrue(option.find(), open);
        assertFalse(main.exists(RECEIPT));
        main.run(verify(FULL, option.group()));
        assertTrue(main.passed());
        assertTrue(main.read(RECEIPT).contains("\"STARTED\""), main.read(RECEIPT));
    }

    /** The selector would have left the test out, which is worth more than the repeat that passes. */
    @Test
    void aMissedFailureTripsTheKillSwitchAlthoughTheRepeatPasses() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        start("-PtestGateMode=shadow");
        TestProject one = checkout("one");
        one.write("build/how", "red");
        one.fail(part(Map.of(":test", "*")));
        one.write("build/how", "green");
        one.run(part(Map.of(":test", "*")));
        assertFalse(main.exists(".test-gate/killswitch.json"));
        String failure = TestProject.failure(main.fail(verify("-PtestGateMode=shadow")));
        assertTrue(failure.contains("MISSED_FAILURE: demo.HowTest"), failure);
        assertTrue(failure.contains("testGateClearKillSwitch"), failure);
        assertTrue(main.exists(".test-gate/killswitch.json"));
        // Only the checkout that gives the verdict has one.
        assertFalse(one.exists(".test-gate/killswitch.json"));
    }

    @Test
    void aTaskOfWhichThePartHasNothingStillComparesItsSetup() throws Exception {
        recorded(AGAIN + """
                if (providers.gradleProperty('off').present) { againTest.enabled = false }
                if (providers.gradleProperty('late').present) {
                    againTest.onlyIf { task -> task.filter.excludeTestsMatching 'late.*'; true }
                }
                """);
        start(FULL);
        TestProject one = checkout("one");
        String disabled = TestProject.failure(one.fail(part(Map.of(":test", "*"), "-Poff")));
        assertTrue(disabled.contains("testGateRunPart cannot accept this run: :againTest did not compare itself with "
                + "the plan in this build."), disabled);
        String changed = TestProject.failure(one.fail(part(Map.of(":test", "*"), "-Plate")));
        assertTrue(changed.contains("The filters or the options of :againTest changed while the build ran"), changed);
        assertEquals(List.of("STARTED", "STARTED"), states());
    }

    /** Each of the tasks can be disabled, and what an earlier build left could pass for its work. */
    @Test
    void aSkippedTaskIsNoResult() throws Exception {
        recorded("""
                test { useJUnitPlatform() }
                def off = providers.gradleProperty('off').orNull
                if (off) { tasks.named(off) { enabled = false } }
                """);
        start();
        TestProject one = checkout("one");
        Map<String, Object> tests = Map.of(":test", "*");
        one.run(part(tests));
        assertEquals(List.of("FINISHED"), states());
        // Before the tests, because nothing says that they started.
        BuildResult unprepared = one.fail(part(tests, "-Poff=testGatePreparePart"));
        assertEquals(FAILED, unprepared.task(":test").getOutcome());
        String prepare = TestProject.failure(unprepared);
        assertTrue(prepare.contains(":test needs the work of testGatePreparePart in this build"), prepare);
        assertEquals(List.of("FINISHED"), states());
        String last = TestProject.failure(one.fail(part(tests, "-Poff=testGateRunPart")));
        assertTrue(last.contains(" for testGateRunPart, but that task did not run"), last);

        // The try of that build is still open.
        String open = TestProject.failure(main.fail(verify()));
        Matcher option = Pattern.compile("-PtestGateUnfinished=part-[0-9a-f-]+").matcher(open);
        assertTrue(option.find(), open);
        main.run(verify(option.group()));
        assertTrue(main.passed());
        String plan = TestProject.failure(main.fail(verify(option.group(), "-Poff=testGatePlan")));
        assertTrue(plan.contains("testGateVerifyParts needs the work of testGatePlan in this build"), plan);
        assertFalse(main.exists(RECEIPT));
        String verdict = TestProject.failure(main.fail(verify(option.group(), "-Poff=testGateVerifyParts")));
        assertTrue(verdict.contains(" for testGateVerifyParts, but that task did not run"), verdict);
        assertFalse(main.exists(RECEIPT));
    }

    /** An action that ends the task early leaves no result and no failure. The gate knows no test of the task. */
    @Test
    void aTaskWithoutAKnownTestThatEndsBeforeItsTestsIsNoGreenRun() throws Exception {
        recorded("""
                test { useJUnitPlatform() }
                sourceSets { scripts }
                tasks.register('scriptTest', Test) {
                    testClassesDirs = sourceSets.scripts.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath + sourceSets.scripts.output
                    useJUnitPlatform()
                    failOnNoDiscoveredTests = false
                    if (providers.gradleProperty('stop').present) {
                        doFirst { throw new StopExecutionException() }
                    }
                }
                """, Map.of("src/scripts/java/demo/Script.java", "package demo;\nclass Script { }\n"));
        start(FULL);
        TestProject one = checkout("one");
        one.run(part(Map.of(":test", "*")));
        Map<String, Object> script = Map.of(":scriptTest", "*");
        BuildResult stopped = one.run(part(script, "-Pstop"));
        assertEquals(SUCCESS, stopped.task(":scriptTest").getOutcome());
        String failure = TestProject.failure(main.fail(verify(FULL)));
        assertTrue(failure.contains("TASK_NOT_EXECUTED: :scriptTest did not run, or did not finish."), failure);
        assertEquals("FAILED", main.json(RECEIPT).get("outcome"));

        // The repeat looks for tests and finds none.
        one.run(part(script));
        main.run(verify(FULL));
        assertTrue(main.passed());
    }

    /** Nothing of the build directory is there in a new checkout, so the start of the part has to wait for the file. */
    @Test
    void anArgumentFileThatATaskWritesIsThereInANewCheckout() throws Exception {
        recorded("""
                def options = layout.buildDirectory.file('junit.args')
                def writeOptions = tasks.register('writeOptions') {
                    outputs.file(options)
                    doLast { options.get().asFile.text = '-Djunit.jupiter.conditions.deactivate=*' }
                }
                test {
                    useJUnitPlatform()
                    dependsOn writeOptions
                    jvmArgs '@build/junit.args'
                }
                ['testGatePlan', 'testGatePrepareRecording'].each { tasks.named(it) { dependsOn writeOptions } }
                // Without a dependency Gradle may choose this order, or the other one.
                if (providers.gradleProperty('late').present) {
                    writeOptions.configure { mustRunAfter 'testGatePreparePart' }
                } else {
                    testGatePreparePart.dependsOn writeOptions
                }
                """);
        start(FULL);
        TestProject one = checkout("one");
        assertFalse(one.exists("build/junit.args"));
        String early = TestProject.failure(one.fail(part(Map.of(":test", "*"), "-Plate")));
        assertTrue(early.contains("there is no such file"), early);
        assertTrue(early.contains("If a task writes the file, let testGatePlan, testGatePrepareRecording, "
                + "testGatePreparePart, testGateListTests, and testGateMergeParts depend on that task."), early);
        assertEquals(List.of(), states());
        one = checkout("two");
        one.run(part(Map.of(":test", "*")));
        main.run(verify(FULL));
        assertTrue(main.passed());
    }

    /** No task of the gate runs, and a build from the configuration cache does not come to the plugin. */
    @Test
    void aCompileErrorLeavesNoEarlierReceipt() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        start();
        TestProject one = checkout("one");
        String[] part = part(Map.of(":test", "*"));
        one.run(part);
        main.run(verify());
        String good = main.read(RECEIPT);
        main.write(RealEngineResultsTest.WORD, "no Java");
        one.write(RealEngineResultsTest.WORD, "no Java");
        one.write(RECEIPT, good);
        for (BuildResult result : List.of(main.fail(verify()), one.fail(part))) {
            assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());
            assertEquals(FAILED, result.task(":compileJava").getOutcome());
        }
        assertFalse(main.exists(RECEIPT));
        assertFalse(one.exists(RECEIPT));
    }

    /** The commit is the same, and the classes are others: only the graph of the plan can show it. */
    @Test
    void aCheckoutThatIsNotTheOneOfThePlanRunsNoTest() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        start();
        TestProject one = checkout("one");
        one.write("notes.txt", "not committed");
        BuildResult dirty = one.fail(part(Map.of(":test", "*")));
        assertTrue(TestProject.failure(dirty).contains("The working tree is not clean: notes.txt."),
                dirty.getOutput());
        assertNull(dirty.task(":test"));
        ThrowawayGit.commitAll(one.directory, "other");
        BuildResult other = one.fail(part(Map.of(":test", "*")));
        assertTrue(TestProject.failure(other).contains("The plan is for the commit "), other.getOutput());
        assertNull(other.task(":test"));
        assertEquals(List.of(), states());
    }

    /** WordTest never ran in the part. Only the state of the build shows it. */
    @Test
    void aStateThatChangesAfterTheTestsLeavesTheTryUnfinished() throws Exception {
        recorded("""
                test { useJUnitPlatform() }
                def state = layout.buildDirectory.file('test-gate/run.json')
                if (providers.gradleProperty('change').present) {
                    test.doLast {
                        state.get().asFile.text = state.get().asFile.text.replace('"part"', '"part" ')
                    }
                }
                """);
        start(FULL);
        TestProject one = checkout("one");
        String failure = TestProject.failure(one.fail(part(Map.of(":test", List.of("demo.CountTest")), "-Pchange")));
        assertTrue(failure.contains("run.json changed while the build ran"), failure);
        assertEquals(List.of("STARTED"), states());
    }

    @Test
    void aPlanWithoutATestStartsNoRunInParts() throws Exception {
        recorded("test { useJUnitPlatform() }\n");
        main.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("word"));
        ThrowawayGit.commitAll(main.directory, "back");
        BuildResult result = main.run(START, "-PtestGateRun=" + run);
        assertTrue(result.getOutput().contains("there is nothing to run in parts"), result.getOutput());
        assertFalse(Files.exists(run.resolve("plan.json")));
        main.run("testGateVerify");
        assertTrue(main.passed());
    }
}
