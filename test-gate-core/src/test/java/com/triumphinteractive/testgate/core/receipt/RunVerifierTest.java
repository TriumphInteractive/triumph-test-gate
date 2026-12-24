package com.triumphinteractive.testgate.core.receipt;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.JunitXmlReports;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import com.triumphinteractive.testgate.core.selection.Reason;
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
    private final SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
    private final SortedMap<String, String> markers = new TreeMap<>(Map.of(":test", "plan"));
    private final SortedMap<String, String> toolchain = new TreeMap<>(Map.of("java", "21"));
    private final Set<String> infrastructure = new HashSet<>();
    private Decision decision = Decision.SCOPED;
    private Decision natural = Decision.SCOPED;
    private boolean appendOnly = true;
    private boolean killSwitch;
    private String head = "h";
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

    private void fullRun() {
        decision = Decision.FULL;
        selected.put(":test", set("p.ATest", "p.BTest"));
        report("p.BTest", counts(0, "x()"));
    }

    private RunVerifier.Result verify() {
        Selection selection = new Selection(decision, natural, "b", "h", false, List.copyOf(plannedFiles.keySet()),
                escalations, selected, wouldSelect, new TreeMap<>(), mayNotRun);
        SelectionDocument plan = new SelectionDocument(selection, "plan", "authoritative", null, "g", "c", "bg",
                appendOnly, new TreeMap<>(Map.of("java", "21")), plannedFiles);
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(), new TreeSet<>(), inventory, new TreeMap<>());
        return RunVerifier.verify(new RunInput(plan, new WorkingTree(head, false, List.of(), files), graph.data(null),
                graphDigest, baseline, baselineDigest, toolchain, markers, reports, infrastructure, killSwitch));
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

    @Test
    void skipCannotMoveBetweenMethods() {
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        report("p.ATest", counts(0, "~one()", "two()"));
        problems("NEW_SKIP", "FEWER_TESTS");
    }

    @Test
    void skipThatRunsNowIsFine() {
        inventory.get(":test").put("p.ATest", counts(0, "one()", "~two()"));
        problems();
    }

    @Test
    void testWithUnknownSourceCannotLoseTestsAndHasTheNotice() {
        graph.put("p/ATest", null, true).supertypes("p/ATest", "p/Base");
        problems();
        report("p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS", "FEWER_TESTS");
        inventory.get(":test").put("p.ATest", counts(0, "[1] x"));
        report("p.ATest", counts(0, "[1] x"));
        problems();
        assertEquals(1, verify().notices().size());
    }

    @Test
    void newTestCannotStandInForAMissingOne() {
        report("p.ATest", counts(0, "one()", "three()"));
        problems("FEWER_TESTS");
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems("FEWER_TESTS");
    }

    @Test
    void editThatIsKnownToRemoveTestsExplainsFewer() {
        report("p.ATest", counts(0, "one()"));
        problems("FEWER_TESTS", "FEWER_TESTS");
        escalations.add(new Reason("TEST_WEAKENED", "file:src/test/java/p/Base.java", "", List.of()));
        problems();
        escalations.clear();
        appendOnly = false;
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
    void collidingNamesOfParameterizedTestsAreSummed() {
        inventory.get(":test").put("p.ATest", counts(0, "[1] x", "[1] x", "[2] y"));
        report("p.ATest", counts(0, "[1] x", "[2] y", "[2] z"));
        problems("FEWER_TESTS");
        report("p.ATest", counts(0, "[1] x", "[1] x", "[2] y"));
        problems();
        assertEquals(List.of(), verify().notices());
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems();
        assertEquals(1, verify().notices().size());
    }

    /** The baseline has one test, and the run reports one test. */
    private void reported(String classBefore, String before, String classNow, String now) throws IOException {
        inventory.get(":test").put("p.ATest", read(classBefore, before));
        report("p.ATest", read(classNow, now));
    }

    private TestCounts read(String className, String name) throws IOException {
        Files.writeString(directory.resolve("TEST-p.ATest.xml"), "<testsuite name='" + className
                + "'><testcase classname='" + className + "' name='" + name + "'/></testsuite>");
        return JunitXmlReports.read(directory).get("p.ATest");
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
    void nestedParameterizedTestHasTheNotice() throws IOException {
        reported("p.ATest$Inner", "[1] x", "p.ATest$Inner", "[1] x");
        plannedFiles.put(A_SOURCE, "1");
        files.put(A_SOURCE, "1");
        problems();
        assertEquals(1, verify().notices().size());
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

    @Test
    void failureProvesNothingIfTheSourcesChanged() {
        fullRun();
        report("p.BTest", counts(1, "x()"));
        files.put("new", "1");
        problems("WORKING_TREE_CHANGED", "TEST_FAILED");
    }
}
