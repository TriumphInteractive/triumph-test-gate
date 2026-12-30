package com.triumphinteractive.testgate.core.receipt;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.JunitXmlReports;
import com.triumphinteractive.testgate.core.coverage.Ledger;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.RunnableTests;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunVerifierTest {

    private static final String A_SOURCE = "src/test/java/p/ATest.java";

    private final GraphFixture graph = new GraphFixture().test(":test", "p/ATest").test(":test", "p/BTest")
            .put("p/Base", "src/test/java/p/Base.java", true).supertypes("p/ATest", "p/Base");
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
    private final SortedMap<String, SortedSet<String>> selected = new TreeMap<>(Map.of(":test", set("p.ATest")));
    private final SortedMap<String, SortedSet<String>> wouldSelect = new TreeMap<>(Map.of(":test", set("p.ATest")));
    private final SortedMap<String, SortedSet<String>> mayNotRun = new TreeMap<>();
    private final List<Reason> escalations = new ArrayList<>();
    private final SortedMap<String, String> plannedFiles = new TreeMap<>();
    private final SortedMap<String, String> files = new TreeMap<>();
    /** The files of the source directories that the commit has, and those that it does not have. */
    private final SortedMap<String, String> plannedSources = new TreeMap<>();
    private final SortedMap<String, String> plannedLocal = new TreeMap<>();
    private final SortedMap<String, String> sources = new TreeMap<>();
    private final SortedMap<String, String> local = new TreeMap<>();
    private String plannedSeal = "sha256";
    private String seal = "sha256";
    private String project = "app";
    private final SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
    private final SortedMap<String, String> markers = new TreeMap<>(Map.of(":test", "plan"));
    private final SortedMap<String, String> toolchain = new TreeMap<>(Map.of("java", "21"));
    private final Set<String> infrastructure = new HashSet<>();
    private Decision decision = Decision.SCOPED;
    private Decision natural = Decision.SCOPED;
    private boolean appendOnly = true;
    private final SortedMap<String, String> editedTests = new TreeMap<>();
    private boolean killSwitch;
    private String head = "h";
    private String base = "b";
    private String graphDigest = "g";
    private String baselineDigest = "c";
    @TempDir
    private Path directory;

    RunVerifierTest() {
        inventory.put(":test", new TreeMap<>(Map.of(
                "p.ATest", counts(0, "one()", "two()"), "p.BTest", counts(0, "x()"))));
        report("p.ATest", counts(0, "one()", "two()"));
    }

    /** @param methods reported invocations; a leading {@code ~} marks a skipped one */
    private static TestCounts counts(int failed, String... methods) {
        SortedMap<String, Integer> executed = new TreeMap<>();
        SortedMap<String, Integer> skipped = new TreeMap<>();
        int skips = 0;
        for (String method : methods) {
            if (method.startsWith("~")) {
                skipped.merge(method.substring(1), 1, Integer::sum);
                skips++;
            } else {
                executed.merge(method, 1, Integer::sum);
            }
        }
        return new TestCounts(methods.length, skips, failed, new TreeMap<>(Map.of("p.ATest", executed)),
                new TreeMap<>(Map.of("p.ATest", skipped)));
    }

    private void report(String test, TestCounts counts) {
        report(":test", test, counts);
    }

    private void report(String task, String test, TestCounts counts) {
        reports.computeIfAbsent(task, key -> new TreeMap<>()).put(test, counts);
    }

    /** A plan that runs everything for such an edit names it as the reason already. */
    @Test
    void warnsAboutEditedTestsThatDidNotRequireAllTests() {
        editedTests.put(A_SOURCE, "test 'one' changed");
        assertEquals(List.of(), verify().notices());
        appendOnly = false;
        RunVerifier.Result result = verify();
        assertEquals(List.of(), result.problems());
        assertEquals(1, result.notices().size());
        assertTrue(result.notices().getFirst().startsWith("WARNING: existing tests changed"), result.notices().getFirst());
        assertTrue(result.notices().getFirst().endsWith(A_SOURCE + "."), result.notices().getFirst());
    }

    private void fullRun() {
        decision = Decision.FULL;
        selected.put(":test", set("p.ATest", "p.BTest"));
        report("p.BTest", counts(0, "x()"));
    }

    /** Every task looks at the classes that are selected for it. */
    static RunnableTests runnable(Selection selection) {
        SortedMap<String, SortedSet<String>> candidates = new TreeMap<>();
        selection.selectedTests().forEach((task, tests) -> candidates.put(task, tests.stream()
                .map(test -> test.replace('.', '/') + ".class").collect(Collectors.toCollection(TreeSet::new))));
        return RunnableTests.of(selection, candidates);
    }

    private RunVerifier.Result verify() {
        Selection selection = new Selection(decision, natural, base, "h", false, List.copyOf(plannedFiles.keySet()),
                escalations, selected, wouldSelect, new TreeMap<>(), mayNotRun, List.of());
        SelectionDocument plan = new SelectionDocument(selection, runnable(selection), "plan", "authoritative", null,
                "g", "c", "bg", appendOnly, editedTests, BodyChanges.RECORDED,
                new TreeMap<>(Map.of("java", "21")), plannedFiles,
                "app", digest(plannedSources, plannedLocal), plannedLocal, plannedSeal);
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(), new TreeSet<>(), inventory, new TreeMap<>());
        return RunVerifier.verify(new RunInput(plan, project, new WorkingTree(head, false, List.of(), files),
                digest(sources, local), local, seal, graph.data(null), graphDigest,
                new GraphFixture().put("p/ATest", A_SOURCE, true, "one()V=1", "two()V=1", "three()V=1", "x()V=1", "y()V=1")
                        .put("p/BTest", "src/test/java/p/BTest.java", true, "x()V=1")
                        .put("p/Base$Cases", "src/test/java/p/Base.java", true, "inherited()V=1").data(null),
                baseline, baselineDigest,
                toolchain, markers, reports, infrastructure, killSwitch));
    }

    private static String digest(SortedMap<String, String> tracked, SortedMap<String, String> untracked) {
        SortedMap<String, String> all = new TreeMap<>(tracked);
        all.putAll(untracked);
        return SourcesDigest.of(all);
    }

    private void problems(String... codes) {
        List<Reason> problems = verify().problems();
        assertEquals(List.of(codes), problems.stream().map(Reason::code).toList(), problems::toString);
    }

    @Test
    void passesWhenEverythingRanAsPlanned() {
        problems();
        fullRun();
        problems();
    }

    @Test
    void emptySelectionNeedsNoRun() {
        selected.put(":test", set());
        reports.clear();
        markers.clear();
        problems();
    }

    @Test
    void changedInputsFail() {
        head = "other";
        problems("HEAD_CHANGED");
        head = "h";
        graphDigest = "other";
        problems("HEAD_GRAPH_CHANGED");
        graphDigest = "g";
        baselineDigest = null;
        problems("BASELINE_CHANGED");
        baselineDigest = "c";
        toolchain.put("java", "25");
        problems("TOOLCHAIN_CHANGED");
    }

    @Test
    void changedFilesFail() {
        plannedFiles.put("a", "1");
        plannedFiles.put("deleted", null);
        files.putAll(plannedFiles);
        problems();
        files.put("a", "2");
        problems("WORKING_TREE_CHANGED");
        files.put("a", "1");
        files.put("b", "1");
        problems("WORKING_TREE_CHANGED");
        files.remove("b");
        files.remove("deleted");
        problems("WORKING_TREE_CHANGED");
    }

    @Test
    void missingAndForeignMarkersFail() {
        markers.clear();
        problems("TASK_NOT_EXECUTED");
        markers.put(":test", "earlier plan");
        problems("STALE_EXECUTION");
    }

    /** Two tasks have the class, as with a split by tag. The baseline ran it in one, and this run in the other one. */
    @Test
    void classWhoseTestsRunInAnotherTaskNeedsNoResultInItsOwn() {
        graph.test(":it", "p/ATest");
        selected.put(":it", set("p.ATest"));
        markers.put(":it", "plan");
        reports.clear();
        report(":it", "p.ATest", counts(0, "one()", "two()"));
        // An edit of the build script can move it, and nothing is missing.
        problems();
        assertEquals(List.of("p.ATest did not run in :test, where it ran in the baseline. The other test tasks ran "
                + "every test that the baseline has of it."), verify().notices());
        report(":it", "p.ATest", counts(0, "one()", "three()"));
        assertEquals(List.of("p.ATest was selected for :test but did not run. Other test tasks have results of it, but "
                + "p.ATest ran 'two()' 0 times in the other tasks, and 1 times in the baseline."),
                verify().problems().stream().map(Reason::message).toList());
        report(":it", "p.ATest", counts(0, "one()", "two()"));

        // The edit gave the class another tag, and its methods are all there.
        graph.put("p/ATest", A_SOURCE, true, "one()V=1", "two()V=1", "three()V=1");
        escalations.add(new Reason("TEST_WEAKENED", "file:" + A_SOURCE, "", List.of()));
        problems();
        // What the other task ran of it in the baseline has to be there too, once for each task.
        inventory.put(":it", new TreeMap<>(Map.of("p.ATest", counts(0, "three()"))));
        problems("FEWER_TESTS");
        inventory.put(":it", new TreeMap<>(Map.of("p.ATest", counts(0, "one()"))));
        problems("TEST_NOT_EXECUTED");
        report(":it", "p.ATest", counts(0, "one()", "one()", "two()"));
        problems();
        inventory.put(":it", new TreeMap<>(Map.of("p.ATest", counts(0, "three()"))));
        report(":it", "p.ATest", counts(0, "one()", "two()", "three()"));
        problems();
        report(":it", "p.ATest", counts(0, "one()", "three()", "four()"));
        assertEquals(List.of("p.ATest was selected for :test but did not run. The plan names an edit of its sources, "
                + "which explains a class whose tests run in another test task now. But p.ATest ran 'two()' 0 times "
                + "in the other tasks, and 1 times in the baseline. The method is still there, so the edit did not "
                + "remove the test: a tag, a condition, or a filter keeps it from running."),
                verify().problems().stream().map(Reason::message).toList());
        // A method that the edit removed is not owed, in no task.
        graph.put("p/ATest", A_SOURCE, true, "one()V=1", "three()V=1", "four()V=1");
        problems();
        assertEquals(List.of("An edit removed 'two()' of p.ATest.",
                "p.ATest did not run in :test, where it ran in the baseline. The other test tasks ran "
                + "every test that the baseline has of it and that its sources still have."), verify().notices());
        inventory.remove(":it");
        report(":it", "p.ATest", counts(0, "one()", "two()"));
        problems();

        // A result of another plan is none.
        markers.put(":it", "earlier plan");
        assertTrue(verify().problems().stream().anyMatch(problem -> problem.message().endsWith(
                "But no other task has a result of it.")));
        markers.put(":it", "plan");
        // Without a commit to compare with, the plan saw no edit, so the missing test has no excuse.
        report(":it", "p.ATest", counts(0, "one()"));
        base = null;
        assertTrue(verify().problems().stream().anyMatch(problem -> problem.code().equals("TEST_NOT_EXECUTED")
                && problem.subject().equals("p.ATest")));
    }

    @Test
    void selectedClassInWhichTheGraphFindsNoTestSaysSo() {
        graph.tests.get(":test").remove("p.ATest");
        reports.clear();
        assertEquals(List.of("p.ATest was selected for :test but did not run. The baseline has results of it, the "
                + "graph finds no test in it, and the plan names no edit of its sources that explains a class without "
                + "tests. If the graph found its tests before, restore them or delete the class; if another test "
                + "engine runs it, it has to run."), verify().problems().stream().map(Reason::message).toList());
    }

    @Test
    void selectedTestThatDidNotRunFails() {
        reports.clear();
        problems("TEST_NOT_EXECUTED");
        mayNotRun.put(":test", set("p.ATest"));
        problems();
    }

    @Test
    void undecidedClassWithoutAReportIsAcceptedIfItsTaskRan() {
        selected.put(":test", set("p.ATest", "p.Helper"));
        problems("TEST_NOT_EXECUTED");
        graph.test(":test", "p/Helper").undecided.add("p.Helper");
        problems();
        assertEquals(1, verify().notices().size());
        fullRun();
        selected.get(":test").add("p.Helper");
        problems();

        markers.put(":test", "other plan");
        problems("STALE_EXECUTION", "TEST_NOT_EXECUTED");
        markers.clear();
        problems("TASK_NOT_EXECUTED", "TEST_NOT_EXECUTED");
        markers.put(":test", "plan");
        wouldSelect.put(":test", set("p.Helper"));
        report("p.Helper", counts(1, "x()"));
        problems("TEST_FAILED");
        reports.get(":test").remove("p.Helper");
        inventory.put(":slow", new TreeMap<>(Map.of("p.Helper", counts(0, "x()"))));
        problems("TEST_NOT_EXECUTED");
    }

    @Test
    void undecidedClassWithAnEmptyReportIsNotProvenEmpty() {
        selected.put(":test", set("p.ATest", "p.Helper"));
        graph.test(":test", "p/Helper").undecided.add("p.Helper");
        report("p.Helper", counts(0));
        problems("TEST_NOT_EXECUTED");
    }

    @Test
    void newTestInTasksThatShareClassesHasToRunInOneOfThem() {
        selected.put(":test", set("p.ATest", "p.New"));
        selected.put(":slow", set("p.New"));
        markers.put(":slow", "plan");
        inventory.put(":slow", new TreeMap<>());
        problems("TEST_NOT_EXECUTED", "TEST_NOT_EXECUTED");
        report(":slow", "p.New", counts(0, "x()"));
        problems();
        selected.get(":slow").add("p.ATest");
        report(":slow", "p.ATest", counts(0, "x()"));
        reports.get(":test").remove("p.ATest");
        problems("TEST_NOT_EXECUTED");
    }

    @Test
    void failureFails() {
        report("p.ATest", counts(1, "one()", "two()"));
        problems("TEST_FAILED");
        report("p.ATest", counts(0, "one()", "two()"));
        report("p.Unreported", new TestCounts(0, 0, 1, new TreeMap<>(), new TreeMap<>()));
        problems("UNSELECTED_TEST_EXECUTED", "TEST_FAILED");
    }

    @Test
    void newSkipFailsAndOldSkipDoesNot() {
        report("p.ATest", counts(0, "one()", "~two()"));
        problems("NEW_SKIP", "FEWER_TESTS");
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        problems();
    }

    private static TestCounts countsOf(String reportedClass, String... methods) {
        TestCounts counts = counts(0, methods);
        return new TestCounts(counts.tests(), counts.skipped(), 0,
                new TreeMap<>(Map.of(reportedClass, counts.methods().get("p.ATest"))),
                new TreeMap<>(Map.of(reportedClass, counts.skippedMethods().get("p.ATest"))));
    }

    private void addNewTest(String... methods) {
        graph.test(":test", "p/NewTest");
        selected.get(":test").add("p.NewTest");
        report("p.NewTest", countsOf("p.NewTest", methods));
    }

    /** The edit of the test source may remove tests, so nothing else reports a missing one. */
    private void weakened() {
        escalations.add(new Reason("TEST_WEAKENED", "file:" + A_SOURCE, "", List.of()));
    }

    /** The plan names a baseline that it could not compare the sources with, so it knows no edit of a test. */
    @Test
    void editDoesNotExplainAMissingTestWithoutACommitToCompareWith() {
        fullRun();
        weakened();
        report("p.ATest", counts(0, "one()"));
        problems();
        base = null;
        problems("FEWER_TESTS");
        assertEquals("p.ATest ran 'two()' 0 times in :test, and 1 times in the baseline. The plan could not compare "
                + "the sources with the commit of the baseline, so an edit of the test cannot explain it: See the "
                + "reasons for the complete run.", verify().problems().getFirst().message());
        report("p.ATest", counts(0, "one()", "two()", "three()"));
        problems();
    }

    /**
     * A class of the baseline that is no test any more has no result and is not selected. With a commit to compare
     * with, the plan saw the edit. Without one, nothing explains it, and the message says why there was none.
     */
    @Test
    void testOfTheBaselineThatIsGoneFailsWithoutACommitToCompareWith() {
        decision = Decision.FULL;
        graph.remove("p/BTest");
        problems("FEWER_TESTS");
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/BTest.java", "deleted", List.of()));
        problems();
        base = null;
        String start = "p.BTest ran 1 tests in :test in the baseline, and this run has no result of it. The plan could "
                + "not compare the sources with the commit of the baseline, so an edit of the test cannot explain it: ";
        problems("FEWER_TESTS");
        assertEquals(start + "See the reasons for the complete run.", verify().problems().getFirst().message());
        escalations.add(new Reason("BASELINE_COMMIT_UNAVAILABLE", "", "The baseline commit b is not in this clone. "
                + "Fetch more history.", List.of()));
        assertEquals(start + "The baseline commit b is not in this clone. Fetch more history.",
                verify().problems().getFirst().message());
        escalations.clear();
        escalations.add(new Reason("BASELINE_UNSEALED", "", "The baseline has no receipt.", List.of()));
        assertEquals(start + "The baseline has no receipt. A run that can check the seal of the baseline decides, "
                + "normally that of CI with the seal key.", verify().problems().getFirst().message());

        // A task of the baseline that does not take part any more has lost its tests in the same way.
        inventory.put(":gone", new TreeMap<>(Map.of("p.CTest", counts(0, "c()"))));
        problems("FEWER_TESTS", "FEWER_TESTS");
        base = "b";
        problems("FEWER_TESTS", "FEWER_TESTS");
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/BTest.java", "deleted", List.of()));
        problems("FEWER_TESTS");
    }

    /**
     * Two tasks ran parts of one class. The class is a test of one of them only now, and that task runs its part as
     * before, which says nothing about the part of the other task.
     */
    @Test
    void partOfASharedClassThatATaskLosesMustRunInTheOtherTasks() {
        fullRun();
        inventory.put(":it", new TreeMap<>(Map.of("p.BTest", counts(0, "y()"))));
        graph.test(":it", "p/BTest");
        selected.put(":it", set("p.BTest"));
        markers.put(":it", "plan");
        report(":it", "p.BTest", counts(0, "y()"));
        problems();

        graph.tests.get(":test").remove("p.BTest");
        selected.put(":test", set("p.ATest"));
        reports.get(":test").remove("p.BTest");
        problems("FEWER_TESTS");
        assertEquals("p.ATest (run by p.BTest) ran 'x()' 0 times in the other tasks, and 1 times in the baseline.",
                verify().problems().getFirst().message());
        report(":it", "p.BTest", counts(0, "x()", "y()"));
        problems();

        // An edit that may remove tests explains it, as in the task itself.
        report(":it", "p.BTest", counts(0, "y()"));
        graph.put("p/BTest", A_SOURCE, true);
        weakened();
        problems();
    }

    /** A test in the source set of another task is the same test, so its counts in the earlier task still bind it. */
    @Test
    void testThatMovedToAnotherTaskIsComparedWithItsEarlierCounts() {
        fullRun();
        problems();
        graph.tests.get(":test").remove("p.BTest");
        graph.test(":it", "p/BTest");
        selected.put(":test", set("p.ATest"));
        selected.put(":it", set("p.BTest"));
        markers.put(":it", "plan");
        reports.get(":test").remove("p.BTest");
        report(":it", "p.BTest", counts(0, "x()"));
        problems();
        report(":it", "p.BTest", counts(0, "~x()"));
        problems("NEW_SKIP", "FEWER_TESTS");
        report(":it", "p.BTest", counts(0, "y()"));
        problems("FEWER_TESTS");

        // A class that the earlier task still has is not moved: the new task runs it with its own tests.
        graph.test(":test", "p/BTest");
        problems();
    }

    @Test
    void skipOfATestThatTheBaselineDoesNotKnowIsANotice() {
        report("p.ATest", counts(0, "one()", "two()", "~three()"));
        problems();
        assertEquals(List.of("p.ATest skipped 'three()' 1 times in :test. The baseline does not know this test. "
                + "Check that it is meant to be skipped."), verify().notices());

        addNewTest("~x()", "~y()");
        problems();
        assertEquals(3, verify().notices().size());
        fullRun();
        problems();
    }

    @Test
    void unknownSkipAndRemovedTestHaveSeparateNotices() {
        weakened();
        report("p.ATest", counts(0, "one()", "~renamed()"));
        problems();
        assertEquals(2, verify().notices().size());
        graph.put("p/ATest", A_SOURCE, true, "two()V=1");
        problems("FEWER_TESTS");
    }

    @Test
    void anEditedMethodCanRunFewerTimesButCannotDisappear() {
        weakened();
        inventory.get(":test").put("p.ATest", counts(0, "check(int)", "check(int)"));
        graph.put("p/ATest", A_SOURCE, true, "check(I)V=1");
        report("p.ATest", counts(0, "check(int)", "~other()"));
        problems();
        report("p.ATest", counts(0, "one()", "~other()"));
        problems("FEWER_TESTS");
    }

    @Test
    void newSkipDoesNotHideAnUnexplainedClassLoss() {
        fullRun();
        graph.remove("p/BTest");
        selected.get(":test").remove("p.BTest");
        reports.get(":test").remove("p.BTest");
        problems("FEWER_TESTS");
        addNewTest("~x()");
        problems("FEWER_TESTS");
        assertEquals(1, verify().notices().size());
    }

    @Test
    void skipInAnotherTaskOfATestThatTheBaselineKnowsFails() {
        inventory.put(":it", new TreeMap<>(Map.of("p.CTest", countsOf("p.CTest", "c()"))));
        graph.test(":it", "p/CTest");
        selected.put(":it", set("p.ATest"));
        markers.put(":it", "plan");
        report(":it", "p.ATest", counts(0, "~one()", "~two()"));
        problems("NEW_SKIP", "NEW_SKIP");
        reports.get(":test").remove("p.ATest");
        report(":it", "p.ATest", counts(0, "~first()", "~second()"));
        problems("TEST_NOT_EXECUTED");
        assertEquals(2, verify().notices().size());
    }

    /** The baseline has no results under the new name, and still says what the tests of the task were. */
    @Test
    void renamedTaskIsComparedWithTheTaskOfTheBaselineThatIsGone() {
        decision = Decision.FULL;
        selected.clear();
        selected.put(":unit", set("p.ATest", "p.BTest"));
        markers.clear();
        markers.put(":unit", "plan");
        reports.clear();
        report(":unit", "p.ATest", counts(0, "one()", "two()"));
        report(":unit", "p.BTest", counts(0, "x()"));
        problems();

        report(":unit", "p.ATest", counts(0, "one()", "~two()"));
        problems("NEW_SKIP", "FEWER_TESTS");
        report(":unit", "p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS");
        reports.get(":unit").remove("p.ATest");
        problems("TEST_NOT_EXECUTED");
    }

    /** A task that was added takes nothing away: the tasks of the baseline are all still there and checked. */
    @Test
    void addedTaskHasNothingToCompareWith() {
        selected.put(":unit", set("p.ATest"));
        markers.put(":unit", "plan");
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        report(":test", "p.ATest", counts(0, "one()", "~two()"));
        report(":unit", "p.ATest", counts(0, "~two()"));
        problems();
    }

    @Test
    void runOfAnotherProjectFails() {
        project = "lib";
        problems("WRONG_PROJECT");
        assertEquals("The tests were selected for the project in app, and this run is for the project in lib.",
                verify().problems().getFirst().message());
    }

    @Test
    void fileOfASourceDirectoryThatChangedAfterThePlanFails() {
        plannedLocal.put("src/x.local", "1");
        local.put("src/x.local", "1");
        plannedSources.put("src/a.txt", "1");
        sources.put("src/a.txt", "1");
        problems();
        local.put("src/x.local", "2");
        problems("WORKING_TREE_CHANGED");
        assertEquals("src/x.local changed after the tests were selected.", verify().problems().getFirst().message());
        local.clear();
        problems("WORKING_TREE_CHANGED");
        plannedLocal.clear();
        local.put("src/y.local", "1");
        problems("WORKING_TREE_CHANGED");
        assertEquals("src/y.local changed after the tests were selected.", verify().problems().getFirst().message());

        // Once for a file that Git also reports.
        plannedLocal.put("src/y.local", "0");
        plannedFiles.put("src/y.local", "0");
        files.put("src/y.local", "1");
        assertEquals(1, verify().problems().size());
    }

    /** The plan has one digest for all files, so it cannot name a file about which Git says nothing. */
    @Test
    void fileOfTheCommitThatChangedInAWayThatGitCallsEqualFailsWithoutAName() {
        plannedSources.put("src/a.txt", "with line feeds");
        sources.put("src/a.txt", "with carriage returns");
        problems("WORKING_TREE_CHANGED");
        assertEquals("The files of the source directories are not the ones that the tests were selected with. Git "
                + "reports no difference, and the commit contains them, so a file changed in a way that Git calls "
                + "equal, such as its line endings, or the source directories are other ones.",
                verify().problems().getFirst().message());
    }

    /** The digests of the files depend on the key, and so does what the plan trusted. */
    @Test
    void runWithAnotherSealThanThePlanFails() {
        plannedSeal = "hmac-sha256 1";
        seal = "hmac-sha256 2";
        // With another key every digest is another one. That is no change of a file.
        plannedLocal.put("src/x.local", "1");
        local.put("src/x.local", "2");
        problems("SEAL_CHANGED");
        assertEquals("The tests were selected with a seal key, and this run has another one. Both need the same "
                + "value of TEST_GATE_SEAL_KEY.", verify().problems().getFirst().message());
        seal = "sha256";
        assertEquals("The tests were selected with a seal key, and this run has none. Both need the same value of "
                + "TEST_GATE_SEAL_KEY.", verify().problems().getFirst().message());
        plannedSeal = "sha256";
        seal = "hmac-sha256 2";
        assertEquals("The tests were selected with no seal key, and this run has one. Both need the same value of "
                + "TEST_GATE_SEAL_KEY.", verify().problems().getFirst().message());
    }

    @Test
    void skipCannotMoveBetweenMethods() {
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        report("p.ATest", counts(0, "~one()", "two()"));
        problems("NEW_SKIP", "FEWER_TESTS");
    }

    @Test
    void extraRunElsewhereCanMaskALostSkipButNotALostExecution() {
        fullRun();
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        report("p.ATest", counts(0, "one()"));
        graph.test(":extra", "p/ATest");
        selected.put(":extra", set("p.ATest"));
        markers.put(":extra", "plan");
        report(":extra", "p.ATest", counts(0, "one()"));
        problems();
        inventory.get(":test").put("p.ATest", counts(0, "one()", "two()"));
        problems("FEWER_TESTS");
        assertTrue(verify().problems().getFirst().message().contains("'two()'"));
        report(":extra", "p.ATest", counts(0, "two()"));
        problems();
    }

    @Test
    void skipThatRunsNowIsFine() {
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        problems();
    }

    @Test
    void aSkippedContainerCanStartRunningItsMethodsButTheClassTotalStillMatters() {
        inventory.get(":test").put("p.ATest", counts(0, "~p.ATest"));
        report("p.ATest", counts(0, "one()", "one()"));
        problems();
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        problems();
        report("p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS");
        assertEquals("p.ATest ran 1 tests in :test, and 2 in the baseline.", verify().problems().getFirst().message());
    }

    @Test
    void testWithUnknownSourceCannotLoseTests() {
        graph.put("p/ATest", null, true).supertypes("p/ATest", "p/Base");
        problems();
        report("p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS");
        inventory.get(":test").put("p.ATest", counts(0, "[1] x"));
        report("p.ATest", counts(0, "[1] x"));
        problems();
        assertEquals(List.of(), verify().notices());
    }

    @Test
    void newTestCannotStandInForAMissingOne() {
        graph.put("p/ATest", A_SOURCE, true, "one()V=1", "two()V=1", "three()V=1");
        report("p.ATest", counts(0, "one()", "three()"));
        problems("FEWER_TESTS");
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems("FEWER_TESTS");
        graph.put("p/ATest", A_SOURCE, true, "one()V=1", "three()V=1");
        problems();
    }

    @Test
    void editThatIsKnownToRemoveTestsExplainsFewer() {
        report("p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS");
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/Base.java", "", List.of()));
        problems();
        escalations.clear();
        appendOnly = false;
        editedTests.put(A_SOURCE, "test 'one' changed");
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems();
    }

    @Test
    void fewerInvocationsOfOneMethodFail() {
        inventory.get(":test").put("p.ATest", counts(0, "row #", "row #", "row #"));
        report("p.ATest", counts(0, "row #", "row #", "other()"));
        problems("FEWER_TESTS");
    }

    @Test
    void differentOpaqueDescriptorsAreNotInterchangeable() {
        inventory.get(":test").put("p.ATest", counts(0, "[1] x", "[1] x", "[2] y"));
        report("p.ATest", counts(0, "[1] x", "[2] y", "[2] z"));
        problems("FEWER_TESTS");
        report("p.ATest", counts(0, "[1] x", "[1] x", "[2] y"));
        problems();
        assertEquals(List.of(), verify().notices());
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems();
        assertEquals(List.of(), verify().notices());
    }

    /** The baseline has one test, and the run reports one test. */
    private void reported(String classBefore, String before, String classNow, String now) throws IOException {
        inventory.get(":test").put("p.ATest", read(classBefore, before));
        report("p.ATest", read(classNow, now));
    }

    private TestCounts read(String className, String name) throws IOException {
        Files.writeString(directory.resolve("TEST-p.ATest.xml"), "<testsuite name='" + className
                + "'><testcase classname='" + className + "' name='" + name + "'/></testsuite>");
        Path owners = directory.resolve("owners.json");
        new Ledger().addReports(JunitXmlReports.read(directory)).write(owners, ":test", "run");
        return TestOwners.results(":test", directory, owners, "run").get("p.ATest");
    }

    @Test
    void displayNameCannotImitateATestOfANestedClass() throws IOException {
        reported("p.ATest$Inner", "check()", "p.ATest", "$Inner: check()");
        problems("FEWER_TESTS");
        reported("p.ATest$Inner", "check()", "p.ATest$Other", "check()");
        problems("FEWER_TESTS");
        reported("p.ATest$Inner", "check()", "p.ATest$Inner", "check()");
        problems();
    }

    @Test
    void addressesAreNoIdentityHashCodes() throws IOException {
        reported("p.ATest", "[1] jane.doe@12345.example", "p.ATest", "[1] jane.doe@67890.example");
        problems("FEWER_TESTS");
        reported("p.ATest", "[1] jane.doe@12345-a", "p.ATest", "[1] jane.doe@67890-a");
        problems("FEWER_TESTS");
    }

    @Test
    void objectWithoutToStringIsTheSameInEveryRun() throws IOException {
        reported("p.ATest", "[1] p.Row@1fa3c, [p.Row@5ca881b5]", "p.ATest", "[1] p.Row@7ffffff, [p.Row@10000]");
        problems();
    }

    /** Known limit: {@code p.item@12} can be a label, and a wrong failure is better than a missed one. */
    @Test
    void hashCodeWithFewerThanFiveDigitsFailsTheCheck() throws IOException {
        reported("p.ATest", "[1] p.Row@1fa3c", "p.ATest", "[1] p.Row@fa3c");
        problems("FEWER_TESTS");
    }

    @Test
    void nestedMethodWithAllInvocationsNeedsNoNotice() throws IOException {
        reported("p.ATest$Inner", "[1] x", "p.ATest$Inner", "[1] x");
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems();
        assertEquals(List.of(), verify().notices());
    }

    @Test
    void unselectedTestFailsTheGateOnlyInAScopedRun() {
        report("p.BTest", counts(0, "x()"));
        problems("UNSELECTED_TEST_EXECUTED");
        decision = Decision.FULL;
        problems();
        report(":other", "p.BTest", counts(0, "x()"));
        problems("UNSELECTED_TEST_EXECUTED");
    }

    @Test
    void killSwitchTrippedInTheMeantimeStopsAScopedRun() {
        killSwitch = true;
        problems("KILLSWITCH_ACTIVE");
        fullRun();
        problems();
    }

    @Test
    void failureOutsideOfTheSelectionIsAMiss() {
        fullRun();
        report("p.BTest", counts(1, "x()"));
        assertEquals(Map.of(":test", set("p.BTest")), verify().missedFailures());
        problems("TEST_FAILED", "MISSED_FAILURE");
        infrastructure.add("p.BTest");
        problems("TEST_FAILED");
        infrastructure.clear();
        natural = Decision.FULL;
        problems("TEST_FAILED");
        natural = Decision.SCOPED;
        wouldSelect.put(":test", set("p.ATest", "p.BTest"));
        problems("TEST_FAILED");
    }

    /** The results of a class, and what it ran of the nested class {@code p.Base$Cases} that it inherits. */
    private static TestCounts withNested(TestCounts own, String... names) {
        TestCounts nested = counts(0, names);
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>(own.methods());
        SortedMap<String, SortedMap<String, Integer>> skipped = new TreeMap<>(own.skippedMethods());
        methods.put("p.Base$Cases", nested.methods().get("p.ATest"));
        skipped.put("p.Base$Cases", nested.skippedMethods().get("p.ATest"));
        return new TestCounts(own.tests() + nested.tests(), own.skipped() + nested.skipped(), own.failed(), methods,
                skipped);
    }

    /** p.ATest and p.BTest inherit a nested class, and each one has the results that it ran of it. */
    @Test
    void resultsOfAnInheritedNestedClassAreComparedForTheClassThatRanThem() {
        fullRun();
        inventory.get(":test").put("p.ATest", withNested(counts(0, "one()", "two()"), "inherited()"));
        inventory.get(":test").put("p.BTest", withNested(counts(0, "x()"), "inherited()"));
        report("p.ATest", withNested(counts(0, "one()", "two()"), "inherited()"));
        report("p.BTest", withNested(counts(0, "x()"), "inherited()"));
        problems();
        // The results of one class do not stand for the other one.
        report("p.ATest", withNested(counts(0, "one()", "two()"), "inherited()", "inherited()"));
        report("p.BTest", counts(0, "x()"));
        assertEquals(List.of(new Reason("FEWER_TESTS", "p.BTest", "p.Base$Cases (run by p.BTest) ran "
                + "'inherited()' 0 times in :test, "
                + "and 1 times in the baseline.", List.of())), verify().problems());
        report("p.BTest", withNested(counts(0, "x()"), "~inherited()"));
        assertEquals(List.of("NEW_SKIP", "FEWER_TESTS"), verify().problems().stream().map(Reason::code).toList());
        assertEquals("p.Base$Cases (run by p.BTest) skipped 'inherited()' 1 times in :test, and 0 times in the "
                        + "baseline.",
                verify().problems().getFirst().message());
    }

    /**
     * A class that inherits the nested class for the first time may skip what the other classes run: it is a new test
     * of that class, as a disabled test that it declares would be.
     */
    @Test
    void skipOfAnInheritedTestIsNewOnlyForTheClassThatHadIt() {
        fullRun();
        inventory.get(":test").put("p.ATest", withNested(counts(0, "one()", "two()"), "inherited()", "~off()"));
        report("p.ATest", withNested(counts(0, "one()", "two()"), "inherited()", "~off()"));
        report("p.BTest", withNested(counts(0, "x()"), "~inherited()", "~off()"));
        problems();
        assertEquals(2, verify().notices().size());
        // The class that ran it before may not skip it.
        report("p.ATest", withNested(counts(0, "one()", "two()"), "~inherited()", "~off()"));
        problems("NEW_SKIP", "FEWER_TESTS");
    }

    @Test
    void onlyAnEditOfTheNestedClassCanExplainItsRemoval() {
        fullRun();
        inventory.get(":test").put("p.BTest", withNested(counts(0, "x()"), "inherited()"));
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/BTest.java", "", List.of()));
        report("p.BTest", withNested(counts(0, "x()"), "~fresh()"));
        problems("FEWER_TESTS");
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/Base.java", "", List.of()));
        problems();
        assertEquals(2, verify().notices().size());
    }

    @Test
    void failureProvesNothingIfTheSourcesChanged() {
        fullRun();
        report("p.BTest", counts(1, "x()"));
        files.put("new", "1");
        problems("WORKING_TREE_CHANGED", "TEST_FAILED");
    }
}
