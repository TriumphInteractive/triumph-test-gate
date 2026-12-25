package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.testClass;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A plugin that repeats failed tests, such as org.gradle.test-retry. Each attempt is a result of its own. */
class RetriedTestsTest {

    private static final String FAILED = "TEST_FAILED: p.UpperTest failed in :test.";
    private RealRun run;

    @BeforeEach
    void twoTestsOfEachClass(@TempDir Path temp) throws Exception {
        run = new RealRun(temp, Tasks.ONE);
        String tests = RealRun.test("a") + RealRun.test("b");
        run.write(EngineProject.UPPER_TEST, testClass("UpperTest", null, tests));
        run.write(LOWER_TEST, testClass("LowerTest", null, tests));
        run.project.repo.commit();
        run.run();
    }

    private static Ran result(String name, boolean failed) {
        return new Ran(List.of("p.UpperTest"), name, null, false, failed);
    }

    private void add(Ran... results) {
        run.first = new ArrayList<>(run.first);
        run.first.addAll(List.of(results));
    }

    @Test
    void baselineOfARecordingWithARetryIsThatOfACleanRun() throws Exception {
        add(result("a()", true), result("a()", true));
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();
        Map<String, Object> tests = CanonicalJson.object(CanonicalJson.object(run.project.json(
                ".test-gate/baseline/coverage.json").get("inventory"), "inventory").get(":test"), ":test");
        assertEquals(Map.of("p.UpperTest", Map.of("a()", 1L, "b()", 1L)),
                CanonicalJson.object(tests.get("p.UpperTest"), "p.UpperTest").get("methods"));

        run.editUpper();
        assertEquals("SCOPED", run.commitPlanAndRun().get("decision"));
        run.passes();
        run.without(ran -> ran.equals(result("a()", false)));
        run.fails("FEWER_TESTS: p.UpperTest ran 'a()' 0 times in :test, and 1 times in the baseline.",
                "FEWER_TESTS: p.UpperTest ran 1 tests in :test, and 2 in the baseline.");
    }

    /** No test of the recording failed for good, but nothing says whether b() is one test or two. */
    @Test
    void recordingInWhichARetryRepeatedOtherTestsIsNoBaseline() throws Exception {
        add(result("a()", true), result("b()", false));
        run.recordResults();
        run.project.expect(2, "merge", run.project.mergeRequest());
        assertTrue(run.project.errors.contains(":test ran 'b()' of p.UpperTest 2 times, and a test of this class "
                + "failed before it passed."), run.project.errors);
    }

    /**
     * The gate lets the task go on after a failure, so a success next to a failure can be that of another test with
     * the same name. And no number of attempts stands for a test that is missing.
     */
    @Test
    void attemptInAGateRunIsAFailure() throws Exception {
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();
        run.editUpper();
        run.commitPlanAndRun();
        add(result("a()", true));
        run.writeResults();
        run.fails(FAILED);
        run.without(ran -> ran.equals(result("b()", false)));
        run.fails(FAILED, "FEWER_TESTS: p.UpperTest ran 'b()' 0 times in :test, and 1 times in the baseline.");
    }

    /** A baseline that has two tests of one name still needs both of them. */
    @Test
    void attemptsDoNotStandForASecondTestWithTheSameName() throws Exception {
        add(result("a()", false));
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();
        run.editUpper();
        run.commitPlanAndRun();
        run.fails("FEWER_TESTS: p.UpperTest ran 'a()' 1 times in :test, and 2 times in the baseline.",
                "FEWER_TESTS: p.UpperTest ran 2 tests in :test, and 3 in the baseline.");
        add(result("a()", true));
        run.writeResults();
        run.fails(FAILED);
    }
}
