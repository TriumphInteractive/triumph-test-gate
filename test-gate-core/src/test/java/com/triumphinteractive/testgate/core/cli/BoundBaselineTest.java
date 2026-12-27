package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A baseline that may not narrow a run still says which tests a complete run has to show. Whether it can be read and
 * whether it may be used for a selection are two questions.
 */
class BoundBaselineTest {

    private static final String ADDER_TEST = "src/test/java/p/AdderTest.java";

    private static Path template;

    @TempDir
    Path temp;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        new EngineProject(template).createWithBaseline();
    }

    private EngineProject project(String name) throws Exception {
        return EngineProject.copyOf(template, temp.toRealPath().resolve(name));
    }

    /**
     * Disables a test that the baseline ran, runs everything, and expects that the verification names the skip.
     *
     * @param code the reason for which the baseline may not narrow the run
     */
    private static void disabledTestOfTheBaselineFails(EngineProject project, String code) throws Exception {
        project.repo.write(ADDER_TEST, EngineProject.test("Adder", "one", "new Adder().add(1, 2);")
                .replace("@Test", "@org.junit.jupiter.api.Disabled @Test"));
        project.repo.commit();
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals("FULL", selection.get("decision"), project.output);
        assertTrue(EngineProject.codes(selection).contains(code), project.output);
        assertNotNull(selection.get("baselineCoverageSha256"), "the plan names the baseline that it was read from");

        project.clearResults();
        project.report("AdderTest", "?one()");
        project.report("UpperTest", "one()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.startsWith("NEW_SKIP: p.AdderTest skipped 'one()' 1 times in " + project.task
                + ", and 0 times in the baseline."), project.errors);
        assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));

        // The same run without the skip passes.
        project.report("AdderTest", "one()");
        project.expect(0, "verify", project.verifyRequest());

        // A test that is missing without an edit of its source fails as well.
        project.report("UpperTest", "other()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.startsWith("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in "
                + (project.task.equals(":test") ? ":test, and 1 times in the baseline."
                        : "the other tasks, and 1 times in the baseline of :test, which does not have the class any "
                                + "more.")), project.errors);
        boolean compared = selection.get("baseCommit") != null;
        assertEquals(!compared, project.errors.contains("The plan could not compare the sources with the commit of "
                + "the baseline, so an edit of the test cannot explain it"), project.errors);
        assertEquals(code.equals("TOOLCHAIN_MISMATCH"), compared);
    }

    /** The plugin names the Java toolchain of each test task with the path of the task. */
    @Test
    void baselineOfAnotherToolchainStillSaysWhichTestsMustRun() throws Exception {
        for (boolean renamed : new boolean[] {false, true}) {
            EngineProject project = project("toolchain-" + renamed);
            project.toolchain.clear();
            project.toolchain.put("java::test", "21.0.11 Corretto");
            project.expect(0, "merge", project.mergeRequest());
            project.toolchain.clear();
            if (renamed) {
                project.task = ":unitTest";
                project.toolchain.put("java::unitTest", "21.0.11 Corretto");
            } else {
                project.toolchain.put("java::test", "21.0.12 Corretto");
            }
            disabledTestOfTheBaselineFails(project, "TOOLCHAIN_MISMATCH");
        }
    }

    @Test
    void baselineWithoutAnAcceptableReceiptStillSaysWhichTestsMustRun() throws Exception {
        EngineProject unsealed = project("unsealed");
        Files.delete(unsealed.root.resolve(".test-gate/baseline/receipt.json"));
        disabledTestOfTheBaselineFails(unsealed, "BASELINE_UNSEALED");

        EngineProject keyed = project("keyed");
        keyed.environment.put("TEST_GATE_SEAL_KEY", "synthetic-test-key");
        disabledTestOfTheBaselineFails(keyed, "BASELINE_UNSEALED");

        EngineProject other = project("other");
        Path receipt = other.root.resolve(".test-gate/baseline/receipt.json");
        Map<String, Object> json = new TreeMap<>(CanonicalJson.readFile(receipt));
        json.put("testClasses", 3);
        CanonicalJson.writeFile(receipt, json);
        disabledTestOfTheBaselineFails(other, "BASELINE_INVALID");
    }

    @Test
    void baselineWhoseCommitIsNotInTheCloneStillSaysWhichTestsMustRun() throws Exception {
        EngineProject project = project("shallow");
        forgetHistory(project);
        disabledTestOfTheBaselineFails(project, "BASELINE_COMMIT_UNAVAILABLE");
    }

    @Test
    void baselineThatCannotBeReadIsNotCompared() throws Exception {
        EngineProject project = project("damaged");
        Files.writeString(project.root.resolve(".test-gate/baseline/coverage.json"), "{}");
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(selection), project.output);
        assertEquals(null, selection.get("baselineCoverageSha256"));
    }

    /** An update of the gate finds the files of the version before it. The message has to say what to do. */
    @Test
    void baselineOfTheOldFormatIsRefusedWithTheWayOut() throws Exception {
        for (String part : List.of("coverage", "graph")) {
            EngineProject project = project("old-" + part);
            Path file = project.root.resolve(".test-gate/baseline/" + part + ".json");
            String text = Files.readString(file);
            int current = part.equals("graph") ? 3 : 2;
            String old = text.replaceFirst("\"schemaVersion\":\\s*" + current, "\"schemaVersion\": 1")
                    .replaceAll("\"(abstractType|spockFeatures)\":\\s*[^,]*,\\s*", "");
            assertEquals(part.equals("graph"), text.contains("\"abstractType\"") && !old.contains("\"abstractType\""));
            assertTrue(old.contains("\"schemaVersion\": 1"));
            Files.writeString(file, old);
            project.graph();
            Map<String, Object> selection = project.plan();
            assertEquals("FULL", selection.get("decision"));
            assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(selection), project.output);
            assertTrue(project.output.contains("FULL: BASELINE_INVALID: The baseline cannot be read: Unsupported "
                    + "schemaVersion 1 of the " + part + ", this version of the gate reads " + current
                    + ". Record a new one with "
                    + "testGateMergeCoverage -PtestGateCollect=true."), project.output);
            assertEquals(null, selection.get("baselineCoverageSha256"));
        }
    }

    /** A test that moves to the source set of another task runs there, and its earlier results still count. */
    @Test
    void testThatMovesToAnotherTaskIsComparedWithItsEarlierResults() throws Exception {
        EngineProject project = project("moved");
        project.secondTask = ":integrationTest";
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        assertEquals("SCOPED", project.plan().get("decision"), project.output);

        Files.createDirectories(project.root.resolve(EngineProject.SECOND_SOURCES + "/p"));
        project.repo.git("mv", EngineProject.UPPER_TEST, EngineProject.SECOND_SOURCES + "/p/UpperTest.java");
        project.repo.commit();
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals(Map.of(":integrationTest", List.of("p.UpperTest"), ":test", List.of("p.AdderTest")),
                selection.get("selectedTests"), project.output);

        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());

        project.reportSecond("UpperTest", "?one()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.startsWith("NEW_SKIP: p.UpperTest skipped 'one()' 1 times in :integrationTest, and "
                + "0 times in the baseline."), project.errors);

        project.reportSecond("UpperTest", "other()");
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in the other tasks, and 1 times in the baseline "
                + "of :test, which does not have the class any more. The method is still there, so the edit did not "
                + "remove the test: a tag, a condition, or a filter keeps it from running.", project.errors.strip());
    }

    /**
     * Two tasks share a class and split its tests by tag. When the class moves to the source set of one of them, the
     * other one loses its part, which the task that still has the class does not run.
     */
    @Test
    void testOfASharedClassThatOneTaskLosesIsLookedForInTheOtherTasks() throws Exception {
        EngineProject project = project("shared");
        project.splitByTag = true;
        project.secondTask = ":integrationTest";
        project.discovery.put("excludeTags", "[slow]");
        project.repo.write(EngineProject.UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Tag("slow") @Test void two() { new Upper().of("y"); }
                }
                """);
        project.repo.commit();
        project.graph();
        project.shard("Adder", "Upper");
        Map<String, Object> second = new TreeMap<>(project.json("build/shards/worker-1-1.json"));
        second.put("task", project.secondTask);
        second.put("tests", Map.of("p.UpperTest", List.of("p/Upper")));
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-2-1.json"), second);
        project.reportSecond("UpperTest", "two()");
        project.repo.write("build/itrecorded", "recording\n");
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();

        Files.createDirectories(project.root.resolve(EngineProject.SECOND_SOURCES + "/p"));
        project.repo.git("mv", EngineProject.UPPER_TEST, EngineProject.SECOND_SOURCES + "/p/UpperTest.java");
        project.repo.commit();
        project.graph();
        project.expect(0, "plan", project.planRequest());
        assertEquals(Map.of(":integrationTest", List.of("p.UpperTest"), ":test", List.of("p.AdderTest")),
                project.json("build/selection.json").get("selectedTests"), project.output);

        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("UpperTest", "two()");
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in the other tasks, and 1 times in the baseline. "
                + "The method is still there, so the edit did not remove the test: a tag, a condition, or a filter "
                + "keeps it from running.", project.errors.strip());

        // The task that has the class now runs both.
        project.reportSecond("UpperTest", "one()", "two()");
        project.expect(0, "verify", project.verifyRequest());
    }

    private static final String KEY = "TEST_GATE_SEAL_KEY";

    /** Leaves a clone that does not have the commit of the baseline, as a shallow one. */
    private static void forgetHistory(EngineProject project) throws Exception {
        project.repo.git("checkout", "-q", "--orphan", "fresh");
        project.repo.commit();
        project.repo.git("branch", "-q", "-D", "main");
        project.repo.git("reflog", "expire", "--expire=now", "--all");
        project.repo.git("gc", "-q", "--prune=now");
    }

    /**
     * Records the baseline, and makes it one that may not narrow a run, in one of the two ways that happen without
     * anything being wrong: the clone does not have its commit, or it is sealed with a key that this run lacks.
     */
    private static void recordWithoutComparison(EngineProject project, boolean shallow) throws Exception {
        if (!shallow) {
            project.environment.put(KEY, "synthetic-test-key");
        }
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
        project.environment.remove(KEY);
        if (shallow) {
            forgetHistory(project);
        }
    }

    private static String cause(EngineProject project, boolean shallow) throws Exception {
        return " The plan could not compare the sources with the commit of the baseline, so an edit of the test cannot "
                + "explain it: " + (shallow ? "The baseline commit " + project.json(".test-gate/baseline/coverage.json")
                        .get("commitSha") + " is not in this clone. Fetch more history."
                : "The receipt of the baseline is not acceptable: it is sealed with a key, and TEST_GATE_SEAL_KEY is "
                        + "not set. A run that can check the seal of the baseline decides, normally that of CI with "
                        + "the seal key.");
    }

    /**
     * The plan saw no edit, so nothing explains a test of the baseline that is gone, whether its class is still there
     * or not. The message says why there was no comparison and what to do.
     */
    @Test
    void testThatVanishesWithoutACommitToCompareWithFails() throws Exception {
        for (boolean shallow : new boolean[] {false, true}) {
            for (boolean deleted : new boolean[] {false, true}) {
                EngineProject project = project("vanished-" + shallow + deleted);
                recordWithoutComparison(project, shallow);
                if (deleted) {
                    project.repo.delete(EngineProject.UPPER_TEST);
                } else {
                    project.repo.write(EngineProject.UPPER_TEST,
                            EngineProject.test("Upper", "one", "new Upper().of(\"x\");").replace("@Test ", ""));
                }
                project.repo.commit();
                project.graph();
                Map<String, Object> selection = project.plan();
                assertEquals(List.of(shallow ? "BASELINE_COMMIT_UNAVAILABLE" : "BASELINE_UNSEALED"),
                        EngineProject.codes(selection), project.output);

                project.clearResults();
                project.report("AdderTest", "one()");
                project.expect(2, "verify", project.verifyRequest());
                assertEquals((deleted ? "FEWER_TESTS: p.UpperTest ran 1 tests in :test in the baseline, and this run "
                        + "has no result of it." : "TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not "
                        + "run.") + cause(project, shallow), project.errors.strip());
                assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
            }
        }
    }

    /**
     * A task leaves a class out by its tag, so the baseline has no result of it. A complete run without a comparison
     * does not have one either, and passes as long as the class has the tests that it had.
     */
    @Test
    void classThatATaskLeavesOutByTagNeedsNoResultWithoutACommitToCompareWith() throws Exception {
        String slowTest = "src/test/java/p/SlowTest.java";
        String tagged = EngineProject.test("Slow", "one", "").replace("class Slow",
                "@org.junit.jupiter.api.Tag(\"slow\") class Slow");
        for (boolean shallow : new boolean[] {false, true}) {
            EngineProject project = project("tagged-" + shallow);
            project.repo.write(slowTest, tagged);
            project.discovery.put("excludeTags", "[slow]");
            project.repo.commit();
            project.graph();
            recordWithoutComparison(project, shallow);
            project.graph();
            Map<String, Object> selection = project.plan();
            assertEquals(List.of(shallow ? "BASELINE_COMMIT_UNAVAILABLE" : "BASELINE_UNSEALED"),
                    EngineProject.codes(selection), project.output);
            assertEquals(Map.of(":test", List.of("p.AdderTest", "p.SlowTest", "p.UpperTest")),
                    selection.get("selectedTests"), "the baseline takes no class out of the run");

            project.clearResults();
            project.report("AdderTest", "one()");
            project.report("UpperTest", "one()");
            project.expect(0, "verify", project.verifyRequest());

            // With another test in it, the baseline does not say what the task finds in the class.
            project.repo.write(slowTest, tagged.replace("@Test void one", "@Test void two() { } @Test void one"));
            project.repo.commit();
            project.graph();
            project.plan();
            project.clearResults();
            project.report("AdderTest", "one()");
            project.report("UpperTest", "one()");
            project.expect(2, "verify", project.verifyRequest());
            assertEquals("TEST_NOT_EXECUTED: p.SlowTest was selected for :test but did not run.",
                    project.errors.strip());
        }
    }
}
