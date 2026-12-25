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
        assertTrue(project.errors.startsWith("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in " + project.task
                + ", and 1 times in the baseline."), project.errors);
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
        project.repo.git("checkout", "-q", "--orphan", "fresh");
        project.repo.commit();
        project.repo.git("branch", "-q", "-D", "main");
        project.repo.git("reflog", "expire", "--expire=now", "--all");
        project.repo.git("gc", "-q", "--prune=now");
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
        assertTrue(project.errors.contains("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in :integrationTest, and 1 "
                + "times in the baseline."), project.errors);
    }
}
