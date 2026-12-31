package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.proof.ProveMutations.Outcome;
import com.triumphinteractive.testgate.proof.ProveMutations.Verdict;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProveMutationsTest {

    private static final Map<String, Object> PLAN = Map.of("planId", "plan-1",
            "selectedTests", Map.of(":test", List.of("p.OneTest", "p.TwoTest")), "mayNotRun", Map.of());
    private static final Map<String, Object> FAILED_TEST = problem("TEST_FAILED", "p.OneTest");

    @TempDir
    Path directory;

    /** Selected for the task in which it passes, the class must not hide that it fails in the other task. */
    @Test
    void sameClassInTwoTasksIsTwoTests() throws IOException {
        report("test", "p.SharedTest", 0);
        report("strict", "p.SharedTest$Nested", 1);
        ProveMutations.Reports reports = ProveMutations.reports(workspace());
        assertEquals(Set.of(":test p.SharedTest", ":strict p.SharedTest"), reports.all());
        assertEquals(Set.of(":strict p.SharedTest"), reports.red());
        assertEquals(Set.of(":test p.SharedTest"), ProveMutations.tests(
                Map.of("wouldSelect", Map.of(":test", List.of("p.SharedTest"), ":strict", List.of())), "wouldSelect"));
    }

    /** The gate names the tasks of a fixture with several projects by their path. */
    @Test
    void reportsOfAFixtureWithSeveralProjectsAreThoseOfTheProjectWithTheGate() throws IOException {
        report("test", "p.OfTheRootTest", 1);
        report("../../app/build/test-results/test", "p.OfTheAppTest", 1);
        report("../../lib/build/test-results/test", "p.OfTheLibraryTest", 1);
        Files.writeString(directory.resolve("app/build.gradle"), "");
        assertEquals(Set.of(":app:test p.OfTheAppTest"), ProveMutations.reports(workspace()).red());
    }

    /** Left out, it would be neither red nor missing for a mutant that needs no complete run. */
    @Test
    void reportThatCannotBeReadIsAnError() throws IOException {
        Path file = directory.resolve("build/test-results/test/TEST-p.OneTest.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<testsuite name=\"p.OneTest\" errors=\"0\" failures=\"1\">");
        assertThrows(IllegalStateException.class, () -> ProveMutations.reports(workspace()));
    }

    /** A mutant that no test notices would pass with an empty selection too, so it is no evidence. */
    @Test
    void summaryCountsTheMutantsThatBrokeATest() {
        Map<String, Object> summary = ProveMutations.summary(List.of(
                result("SCOPED", Set.of(), Set.of(":test p.OneTest")),
                result("SCOPED", Set.of(":test p.OneTest"), null),
                result("SCOPED", Set.of(), Set.of()),
                result("FULL", Set.of(), null)));
        assertEquals(3, summary.get("scoped"));
        assertEquals(2, summary.get("scopedThatBrokeATest"));
        assertEquals(1, summary.get("scopedThatBrokeNoTest"));
        assertEquals(1, summary.get("full"));
    }

    /** Each attempt writes its log, and one attempt more than planned is an error of the test. */
    private ProveMutations.Result afterALoss(List<Outcome> outcomes, List<String> texts) throws Exception {
        Iterator<String> rest = texts.iterator();
        Iterator<Outcome> outcome = outcomes.iterator();
        ProveMutations.Result result = ProveMutations.repeatedAfterALoss(directory, "m", () -> {
            Files.writeString(directory.resolve("m.log"), rest.next());
            return new ProveMutations.Result(null, outcome.next(), "why", new TreeMap<>(Map.of("id", "m")));
        });
        assertFalse(rest.hasNext(), "an attempt is missing");
        return result;
    }

    @Test
    void mutantWhoseDaemonWasLostIsRepeatedOnceAndSaysSo() throws Exception {
        String lost = "* What went wrong:\nGradle build daemon disappeared unexpectedly (it may have been killed)\n";
        ProveMutations.Result repeated = afterALoss(List.of(Outcome.FAILED, Outcome.PASSED), List.of(lost, "fine"));
        assertEquals(Outcome.PASSED, repeated.outcome());
        assertEquals(Map.of("reason", "Gradle build daemon disappeared unexpectedly", "firstProblem", "why",
                "firstLogs", List.of("void-m.log")), repeated.data().get("repeated"));
        assertEquals(lost, Files.readString(directory.resolve("void-m.log")));
        assertEquals(List.of("m"), ProveMutations.summary(List.of(repeated)).get("repeatedAfterALostDaemon"));
        Files.delete(directory.resolve("void-m.log"));

        // A second loss stays a failure.
        ProveMutations.Result twice = afterALoss(List.of(Outcome.FAILED, Outcome.FAILED), List.of(lost, lost));
        assertEquals(Outcome.FAILED, twice.outcome());
        assertNotNull(twice.data().get("repeated"));
        Files.delete(directory.resolve("void-m.log"));

        // Nothing else is repeated: no other failure, and no mutant that escaped.
        assertNull(afterALoss(List.of(Outcome.FAILED), List.of("a test failed")).data().get("repeated"));
        assertNull(afterALoss(List.of(Outcome.ESCAPED), List.of(lost)).data().get("repeated"));
    }

    private static ProveMutations.Result result(String decision, Set<String> gated, Set<String> complete) {
        TreeMap<String, Object> data = new TreeMap<>(Map.of("decision", decision, "selected", 1, "total", 4,
                "reasonCodes", new TreeSet<>(Set.of("POLICY_PATH")), "failedTests", new TreeSet<>(gated)));
        if (complete != null) {
            data.put("fullRunFailedTests", new TreeSet<>(complete));
        }
        return new ProveMutations.Result(null, Outcome.PASSED, null, data);
    }

    @Test
    void killCountsOnlyIfTheGateReportedIt() throws IOException {
        report("test", "p.OneTest", 1);
        report("test", "p.TwoTest", 0);
        ProveMutations.Reports reports = ProveMutations.reports(workspace());
        // A build that failed for another reason than its tests, such as a broken task, has red reports as well.
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports));

        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST));
        assertNull(ProveMutations.unreported(workspace(), PLAN, reports));

        receipt("plan-0", "FAILED", 1, List.of(FAILED_TEST));
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports), "receipt of another plan");
        receipt("plan-1", "PASSED", 1, List.of(FAILED_TEST));
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports), "the gate passed");
        receipt("plan-1", "FAILED", 0, List.of(FAILED_TEST));
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports), "failed for something else");
    }

    /** A gate that fails because a test task did not run has not shown that the selected tests catch the mutant. */
    @Test
    void killNeedsEverySelectedTestAndNoOtherProblem() throws IOException {
        report("test", "p.OneTest", 1);
        report("test", "p.TwoTest", 0);
        ProveMutations.Reports reports = ProveMutations.reports(workspace());

        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST, problem("TASK_NOT_EXECUTED", ":smoke")));
        assertEquals("the gate failed for more than failed tests: [TASK_NOT_EXECUTED (:smoke)]",
                ProveMutations.unreported(workspace(), PLAN, reports));
        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST, problem("TEST_NOT_EXECUTED", "p.ThreeTest")));
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports));
        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST, problem("FEWER_TESTS", "p.TwoTest")));
        assertNotNull(ProveMutations.unreported(workspace(), PLAN, reports));

        // Whatever the receipt says: the plan and the reports are read here, too.
        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST));
        Map<String, Object> wider = new TreeMap<>(PLAN);
        wider.put("selectedTests", Map.of(":test", List.of("p.OneTest", "p.TwoTest"), ":smoke", List.of("p.OneTest")));
        assertEquals("the plan selected [:smoke p.OneTest], but they have no report",
                ProveMutations.unreported(workspace(), wider, reports));
        // A class that had no tests in the baseline may still have none.
        wider.put("mayNotRun", Map.of(":smoke", List.of("p.OneTest")));
        assertNull(ProveMutations.unreported(workspace(), wider, reports));
    }

    /** Another red test must not hide that a test, which the mutant is known to break, is selected and passes. */
    @Test
    void theTestsThatAMutantBreaksMustBeRedAndNotOnlySelected() {
        TreeSet<String> killedBy = new TreeSet<>(Set.of("p.OneTest", "p.TwoTest"));
        TreeSet<String> selected = new TreeSet<>(Set.of("p.OneTest", "p.TwoTest", "p.ThreeTest"));

        assertNull(ProveMutations.notKilledBy(killedBy, selected, selected));
        assertNull(ProveMutations.notKilledBy(killedBy, selected, killedBy));
        assertNull(ProveMutations.notKilledBy(new TreeSet<>(), selected, new TreeSet<>(Set.of("p.ThreeTest"))));
        assertEquals("these tests are selected and must fail with the mutant, but did not: [p.TwoTest]",
                ProveMutations.notKilledBy(killedBy, selected, new TreeSet<>(Set.of("p.OneTest", "p.ThreeTest"))));
        assertEquals("does not select every test that the mutant breaks: [p.TwoTest]", ProveMutations.notKilledBy(
                killedBy, new TreeSet<>(Set.of("p.OneTest")), new TreeSet<>(Set.of("p.OneTest"))));
    }

    /** The proof decides for itself what a kill is, and each part of that is asked wherever the question is put. */
    @Test
    void killNeedsARedTestThatThePlanSelectedAndThatTheReceiptNames() throws IOException {
        report("test", "p.OneTest", 0);
        report("test", "p.TwoTest", 0);
        receipt("plan-1", "FAILED", 0, List.of(FAILED_TEST));
        assertEquals("the build failed, but no report of a test is red",
                ProveMutations.unreported(workspace(), PLAN, ProveMutations.reports(workspace())));

        // Red, and the gate says so, but the plan did not select it: the selection did not catch the mutant.
        report("test", "p.OtherTest", 1);
        ProveMutations.Reports reports = ProveMutations.reports(workspace());
        receipt("plan-1", Map.of("p.OneTest", 0, "p.TwoTest", 0, "p.OtherTest", 1),
                List.of(problem("TEST_FAILED", "p.OtherTest")));
        assertEquals("tests failed that the plan did not select: [:test p.OtherTest]",
                ProveMutations.unreported(workspace(), PLAN, reports));
        // Selected in another task is not selected here.
        Map<String, Object> elsewhere = new TreeMap<>(PLAN);
        elsewhere.put("selectedTests",
                Map.of(":test", List.of("p.OneTest", "p.TwoTest"), ":smoke", List.of("p.OtherTest")));
        elsewhere.put("mayNotRun", Map.of(":smoke", List.of("p.OtherTest")));
        assertEquals("tests failed that the plan did not select: [:test p.OtherTest]",
                ProveMutations.unreported(workspace(), elsewhere, reports));

        // Selected and red, and the receipt counts the failure, but does not name it as the problem.
        Map<String, Object> wider = new TreeMap<>(PLAN);
        wider.put("selectedTests", Map.of(":test", List.of("p.OneTest", "p.TwoTest", "p.OtherTest")));
        assertNull(ProveMutations.unreported(workspace(), wider, reports));
        receipt("plan-1", Map.of("p.OneTest", 0, "p.TwoTest", 0, "p.OtherTest", 1), List.of());
        assertEquals("the receipt has TEST_FAILED for [], but the reports are red for [p.OtherTest]",
                ProveMutations.unreported(workspace(), wider, reports));
        receipt("plan-1", Map.of("p.OneTest", 0, "p.TwoTest", 0, "p.OtherTest", 1), List.of(FAILED_TEST));
        assertEquals("the receipt has TEST_FAILED for [p.OneTest], but the reports are red for [p.OtherTest]",
                ProveMutations.unreported(workspace(), wider, reports));
    }

    /**
     * The daemon of a build was killed in the test task: the plan was there, no test was red, and the mutant was called
     * escaped. It is a failure of the proof, which stays red, and the problem says what happened.
     */
    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void gateBuildThatEndsWithoutAReceiptIsAFailureAndNoEscape(String end) throws IOException {
        Path log = directory.resolve("mutant.log");
        Files.writeString(log, String.join(end, "> Task :test", "", "FAILURE: Build failed with an exception.", "",
                "* What went wrong:", "Gradle build daemon disappeared unexpectedly (it may have been killed or may "
                + "have crashed)", "", "* Try:", "> Run with --info or --debug option to get more log output.", ""));
        String lost = "the gate build ended without a receipt (Gradle build daemon disappeared unexpectedly (it may "
                + "have been killed or may have crashed)), so it says nothing about the mutant";
        assertEquals(new Verdict(Outcome.FAILED, lost), noKill(log, 1));
        // Also with reports, red or green, that the tests wrote before.
        report("test", "p.TwoTest", 0);
        assertEquals(new Verdict(Outcome.FAILED, lost), noKill(log, 1));
        report("test", "p.OneTest", 1);
        assertEquals(new Verdict(Outcome.FAILED, lost), noKill(log, 1));

        Files.writeString(log, String.join(end, "* What went wrong:", "Execution failed for task ':test'.",
                "> Process finished with exit value 1", "", "* Try:", ""));
        assertEquals("the gate build ended without a receipt (Execution failed for task ':test'. > Process finished "
                + "with exit value 1), so it says nothing about the mutant", noKill(log, 1).problem(), "two lines");

        // Nothing says that the gate ran, although the build passed.
        Files.writeString(log, "BUILD SUCCESSFUL in 5s\n");
        assertEquals(new Verdict(Outcome.FAILED, "the gate build ended without a receipt (its log names no cause), so "
                + "it says nothing about the mutant"), noKill(log, 0));
        assertFalse(Outcome.FAILED.passes());
    }

    /** With a receipt the gate had its say: a mutant that got through has escaped, and that is red as well. */
    @Test
    void mutantThatTheGateLetsThroughHasEscaped() throws IOException {
        Path log = Files.writeString(directory.resolve("mutant.log"), "BUILD SUCCESSFUL in 5s\n");
        report("test", "p.OneTest", 0);
        report("test", "p.TwoTest", 0);
        receipt("plan-1", "PASSED", 0, List.of());
        assertEquals(new Verdict(Outcome.ESCAPED, "no selected test failed"), noKill(log, 0));
        report("test", "p.OneTest", 1);
        assertEquals(new Verdict(Outcome.ESCAPED, "the gate passed with failed tests"), noKill(log, 0));
        assertFalse(Outcome.ESCAPED.passes());

        receipt("plan-0", "FAILED", 1, List.of(FAILED_TEST));
        assertEquals(Outcome.FAILED, noKill(log, 1).outcome(), "the receipt of another plan");
        receipt("plan-1", "FAILED", 1, List.of(FAILED_TEST));
        assertNull(noKill(log, 1), "a kill");
    }

    private Verdict noKill(Path log, int exit) throws IOException {
        return ProveMutations.noKill(workspace(), log, exit, PLAN, ProveMutations.reports(workspace()));
    }

    private Workspace workspace() {
        return new Workspace(directory, directory);
    }

    private static Map<String, Object> problem(String code, String subject) {
        return Map.of("code", code, "subject", subject, "message", code, "path", List.of());
    }

    private void receipt(String planId, String outcome, int failed, List<Map<String, Object>> problems)
            throws IOException {
        CanonicalJson.writeFile(directory.resolve("build/test-gate/receipt.json"), Map.of("planId", planId, "outcome",
                outcome, "problems", problems, "executedInventory", Map.of(":test", Map.of(
                        "p.OneTest", Map.of("failed", failed), "p.TwoTest", Map.of("failed", 0)))));
    }

    /** A failed run of the task test, with the number of failures of each class. */
    private void receipt(String planId, Map<String, Integer> failures, List<Map<String, Object>> problems)
            throws IOException {
        Map<String, Object> tests = new TreeMap<>();
        failures.forEach((test, failed) -> tests.put(test, Map.of("failed", failed)));
        CanonicalJson.writeFile(directory.resolve("build/test-gate/receipt.json"), Map.of("planId", planId, "outcome",
                "FAILED", "problems", problems, "executedInventory", Map.of(":test", tests)));
    }

    private void report(String task, String name, int failures) throws IOException {
        Path file = directory.resolve("build/test-results").resolve(task).resolve("TEST-" + name + ".xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<testsuite name=\"" + name + "\" tests=\"1\" skipped=\"0\" failures=\"" + failures
                + "\" errors=\"0\">");
    }
}
