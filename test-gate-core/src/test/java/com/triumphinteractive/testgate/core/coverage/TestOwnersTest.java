package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The reports have the form in which Gradle wrote them for such classes, without the time and the host: Gradle 9.9.4
 * writes a file for each class that ran a nested class, and Gradle 9.0.0 one file with the test cases of all.
 */
class TestOwnersTest {

    private static final String NESTED = "p.Base$Cases";
    private static final List<String> FIRST = List.of("p.FirstTest", NESTED);
    private static final List<String> SECOND = List.of("p.SecondTest", NESTED);

    @TempDir
    Path directory;

    private Path reports;
    private Path file;
    private Ledger ledger = new Ledger();

    @BeforeEach
    void create() throws IOException {
        reports = Files.createDirectories(directory.resolve("reports"));
        file = directory.resolve("owners.json");
    }

    /**
     * @param name  of the file, after {@code TEST-}
     * @param cases names of test cases; one that begins with {@code !} failed, one with {@code ?} was skipped
     */
    private void report(String name, String className, String... cases) throws IOException {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuite name=\""
                + className + "\" tests=\"" + cases.length + "\" skipped=\"0\" failures=\"0\" errors=\"0\" time=\"0.004\">\n"
                + "  <properties/>\n");
        for (String test : cases) {
            boolean failed = test.startsWith("!");
            boolean skipped = test.startsWith("?");
            xml.append("  <testcase name=\"").append(failed || skipped ? test.substring(1) : test)
                    .append("\" classname=\"").append(className).append("\" time=\"0.001\">")
                    .append(failed ? "<failure/>" : skipped ? "<skipped/>" : "").append("</testcase>\n");
        }
        Files.writeString(reports.resolve("TEST-" + name + ".xml"), xml.append("  <system-out>"
                + "<![CDATA[]]></system-out>\n  <system-err><![CDATA[]]></system-err>\n</testsuite>\n").toString());
    }

    private SortedMap<String, TestCounts> results() throws IOException {
        ledger.write(file, ":test", "plan");
        return read("plan");
    }

    private SortedMap<String, TestCounts> read(String marker) throws IOException {
        return TestOwners.results(":test", reports, file, marker);
    }

    private List<String> refused(String marker) {
        return assertThrows(TestOwnersException.class, () -> read(marker)).problems();
    }

    /** The one difference between the test owners and the reports. */
    private String difference() throws IOException {
        ledger.write(file, ":test", "plan");
        List<String> problems = refused("plan");
        assertEquals(1, problems.size(), problems::toString);
        String start = ":test has test owners that do not agree with its reports (" + file + "): ";
        String end = ". Run the build again. The task then writes both together. If it happens again, look at the "
                + "directory of the JUnit XML reports of :test: either another task writes TEST-*.xml files there too, or "
                + "this version of Gradle reports these results in a form that the gate does not know.";
        assertTrue(problems.getFirst().startsWith(start) && problems.getFirst().endsWith(end), problems::toString);
        return problems.getFirst().substring(start.length(), problems.getFirst().length() - end.length());
    }

    private static TestCounts counts(int tests, int skipped, int failed, Map<String, Map<String, Integer>> methods,
            Map<String, Map<String, Integer>> skippedMethods) {
        SortedMap<String, SortedMap<String, Integer>> executed = new TreeMap<>();
        methods.forEach((className, names) -> executed.put(className, new TreeMap<>(names)));
        SortedMap<String, SortedMap<String, Integer>> left = new TreeMap<>();
        skippedMethods.forEach((className, names) -> left.put(className, new TreeMap<>(names)));
        return new TestCounts(tests, skipped, failed, executed, left);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eachResultCountsForTheOutermostClassOfItsChain(boolean filePerRun) throws IOException {
        if (filePerRun) {
            report(NESTED + "-1", NESTED, "inherited()", "?off()");
            report(NESTED + "-2", NESTED, "!inherited()", "?off()");
        } else {
            report(NESTED, NESTED, "inherited()", "?off()", "!inherited()", "?off()");
        }
        report("p.FirstTest", "p.FirstTest", "own()");
        ledger.tests(List.of("p.FirstTest"), "own()", 1, 0, 0)
                .tests(FIRST, "inherited()", 1, 0, 0).tests(FIRST, "off()", 0, 1, 0)
                .tests(SECOND, "inherited()", 1, 0, 1).tests(SECOND, "off()", 0, 1, 0);
        assertEquals(Map.of(
                "p.FirstTest", counts(3, 1, 0, Map.of(NESTED, Map.of("inherited()", 1), "p.FirstTest",
                        Map.of("own()", 1)), Map.of(NESTED, Map.of("off()", 1))),
                "p.SecondTest", counts(2, 1, 1, Map.of(NESTED, Map.of("inherited()", 1)),
                        Map.of(NESTED, Map.of("off()", 1)))), results());
    }

    /** A suite runs a class that also runs on its own, and a class that JUnit runs on its own can be a nested one. */
    @Test
    void suiteAndStaticNestedClass() throws IOException {
        report("p.OldTest", "p.OldTest", "old", "old");
        report("p.Outer$PartTest", "p.Outer$PartTest", "part");
        ledger.tests(List.of("p.OldSuite", "p.OldTest"), "old", 1, 0, 0).tests(List.of("p.OldTest"), "old", 1, 0, 0)
                .tests(List.of("p.Outer$PartTest"), "part", 1, 0, 0);
        assertEquals(Map.of(
                "p.OldSuite", counts(1, 0, 0, Map.of("p.OldTest", Map.of("old", 1)), Map.of()),
                "p.OldTest", counts(1, 0, 0, Map.of("p.OldTest", Map.of("old", 1)), Map.of()),
                "p.Outer", counts(1, 0, 0, Map.of("p.Outer$PartTest", Map.of("part", 1)), Map.of())), results());
    }

    /**
     * A disabled template, an empty factory, and an aborted one, as Gradle 9.4.1 and 9.9.4 write them and as Gradle
     * 9.0.0 does. The counts are the same.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void containersWithoutAChildAreResults(boolean allWritten) throws IOException {
        report("p.ATest", "p.ATest", allWritten ? new String[] {"one()", "?shown", "empty()", "?aborted()"}
                : new String[] {"one()", "?check(int)", "?aborted()"});
        List<String> chain = List.of("p.ATest");
        ledger.tests(chain, "one()", 1, 0, 0).childless(chain, "shown", "check(int)", 0, 1, 0)
                .childless(chain, "empty()", "empty()", 1, 0, 0).childless(chain, "aborted()", "aborted()", 0, 1, 0);
        assertEquals(Map.of("p.ATest", counts(4, 2, 0, Map.of("p.ATest", Map.of("one()", 1, "empty()", 1)),
                Map.of("p.ATest", Map.of("check(int)", 1, "aborted()", 1)))), results());
    }

    /** No Gradle version writes the empty factory and leaves the skipped template out, or the other way round. */
    @Test
    void reportsMustHaveOneOfTheTwoFormsAsAWhole() throws IOException {
        List<String> chain = List.of("p.ATest");
        ledger.childless(chain, "shown", "check(int)", 0, 1, 0).childless(chain, "empty()", "empty()", 1, 0, 0);
        report("p.ATest", "p.ATest", "empty()");
        assertEquals("p.ATest has 'shown' 0 times executed, 0 times skipped, and 0 times failed in the reports, and 0, "
                + "1, and 0 times in the test owners", difference());
        report("p.ATest", "p.ATest", "?shown");
        assertEquals("p.ATest has 'empty()' 0 times executed, 0 times skipped, and 0 times failed in the reports, and "
                + "1, 0, and 0 times in the test owners", difference());
        report("p.ATest", "p.ATest", "?empty()", "?check(int)");
        assertEquals("p.ATest has 'empty()' 0 times executed, 1 times skipped, and 0 times failed in the reports, and "
                + "0, 0, and 0 times in the test owners", difference());
        report("p.ATest", "p.ATest");
        assertEquals("p.ATest has 'check(int)' 0 times executed, 0 times skipped, and 0 times failed in the reports, "
                + "and 0, 1, and 0 times in the test owners", difference());
    }

    /**
     * Gradle calls a disabled {@code @ParameterizedClass} a success and writes it into the report of the class around
     * it, or of the test run, or not at all. It ran no test, which is a skip.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classWithoutAnyTestIsASkippedOne(boolean allWritten) throws IOException {
        report("p.HostTest", "p.HostTest", allWritten ? new String[] {"own()", "Off"} : new String[] {"own()"});
        if (allWritten) {
            report("Gradle-Test-Run--test", "Gradle Test Run :test", "OffTest");
        }
        ledger.tests(List.of("p.HostTest"), "own()", 1, 0, 0)
                .childless(List.of("p.HostTest", "p.HostTest$Off"), "Off", "p.HostTest$Off", 1, 0, 0)
                .childless(List.of("p.OffTest"), "OffTest", "p.OffTest", 1, 0, 0);
        assertEquals(Map.of(
                "p.HostTest", counts(2, 1, 0, Map.of("p.HostTest", Map.of("own()", 1)),
                        Map.of("p.HostTest$Off", Map.of("p.HostTest$Off", 1))),
                "p.OffTest", counts(1, 1, 0, Map.of(), Map.of("p.OffTest", Map.of("p.OffTest", 1)))), results());
    }

    @Test
    void namesAreComparedWithoutIdentityHashCodes() throws IOException {
        report(NESTED, NESTED, "[1] p.Row@1fa3c9", "[1] p.Row@2bb44a");
        ledger.tests(FIRST, "[1] p.Row@5cc001", 1, 0, 0).tests(SECOND, "[1] p.Row@77aa02", 1, 0, 0);
        assertEquals(Map.of(NESTED, new TreeMap<>(Map.of("[1] p.Row#", 1))), results().get("p.FirstTest").methods());
        // Two names that differ only in the hash code are two names of the build, and one name of the engine.
        ledger.tests(SECOND, "[1] p.Row@77aa03", 1, 0, 0);
        assertEquals("p.Base$Cases has '[1] p.Row#' 2 times executed, 0 times skipped, and 0 times failed in the "
                + "reports, and 3, 0, and 0 times in the test owners", difference());
    }

    @Test
    void failureOfASuiteCountsForEveryClassThatRanIt() throws IOException {
        Files.writeString(reports.resolve("TEST-p.Base$Cases.xml"), "<testsuite name='" + NESTED + "' errors='1'>"
                + "<testcase name='inherited()' classname='" + NESTED + "'/>"
                + "<testcase name='inherited()' classname='" + NESTED + "'/></testsuite>");
        Files.writeString(reports.resolve("TEST-p.Lost$Part.xml"), "<testsuite name='p.Lost$Part' errors='1'/>");
        ledger.tests(FIRST, "inherited()", 1, 0, 0).tests(SECOND, "inherited()", 1, 0, 0);
        SortedMap<String, TestCounts> results = results();
        assertEquals(List.of("p.FirstTest", "p.Lost", "p.SecondTest"), List.copyOf(results.keySet()));
        results.values().forEach(counts -> assertEquals(1, counts.failed()));
        assertEquals(0, results.get("p.Lost").tests());
    }

    /** Also for a class that has nothing to do with an inherited one: an omission is as visible as a surplus. */
    @Test
    void everyResultMustBeInBoth() throws IOException {
        report("p.ATest", "p.ATest", "one()", "one()", "?two()");
        List<String> chain = List.of("p.ATest");
        ledger.tests(chain, "one()", 2, 0, 0);
        assertEquals("p.ATest has 'two()' 0 times executed, 1 times skipped, and 0 times failed in the reports, and 0, "
                + "0, and 0 times in the test owners", difference());
        ledger.tests(chain, "two()", 0, 1, 0);
        results();
        ledger.tests(chain, "two()", 1, 0, 1);
        assertEquals("p.ATest has 'two()' 0 times executed, 1 times skipped, and 0 times failed in the reports, and 1, "
                + "1, and 1 times in the test owners", difference());

        ledger = new Ledger().tests(chain, "one()", 2, 0, 0).tests(chain, "two()", 0, 1, 0)
                .tests(List.of("p.BTest"), "gone()", 1, 0, 0);
        String gone = "p.BTest has 'gone()' 0 times executed, 0 times skipped, and 0 times failed in the reports, and "
                + "1, 0, and 0 times in the test owners";
        assertEquals(gone, difference());
        report("p.CTest", "p.CTest", "more()");
        ledger = new Ledger().tests(chain, "one()", 2, 0, 0).tests(chain, "two()", 0, 1, 0);
        assertEquals("p.CTest has 'more()' 1 times executed, 0 times skipped, and 0 times failed in the reports, and "
                + "0, 0, and 0 times in the test owners", difference());
        // Also without any report, as after something deleted them.
        ledger = new Ledger().tests(List.of("p.BTest"), "gone()", 1, 0, 0);
        for (String name : List.of("p.ATest", "p.CTest")) {
            Files.delete(reports.resolve("TEST-" + name + ".xml"));
        }
        assertEquals(gone, difference());
        Files.delete(reports);
        assertEquals(gone, difference());
    }

    @Test
    void onlyTheFirstDifferencesAreListed() throws IOException {
        for (int i = 0; i < 25; i++) {
            ledger.tests(List.of("p.ATest"), "test" + (char) ('a' + i) + "()", 1, 0, 0);
        }
        ledger.write(file, ":test", "plan");
        List<String> problems = refused("plan");
        assertEquals(11, problems.size());
        assertTrue(problems.get(9).contains("p.ATest has 'testj()'"), problems::toString);
        assertEquals(":test has 15 more such differences.", problems.getLast());
    }

    /** What Gradle 9.9.4 wrote with {@code mergeReruns} for a test that failed and then passed. */
    @Test
    void mergedRetriesAreNamed() throws IOException {
        Files.writeString(reports.resolve("TEST-p.FlakyTest.xml"), "<testsuite name='p.FlakyTest' tests='1' "
                + "failures='0' errors='0'><testcase name='trial()' classname='p.FlakyTest'>"
                + "<flakyFailure message='x' type='y'/></testcase></testsuite>");
        ledger.tests(List.of("p.FlakyTest"), "trial()", 2, 0, 1).write(file, ":test", "plan");
        List<String> problems = refused("plan");
        assertEquals(1, problems.size());
        assertTrue(problems.getFirst().endsWith("The reports have retries that are merged into one test case. Set "
                + "reports.junitXml.mergeReruns to false for this task."), problems::toString);
    }

    @Test
    void taskWithAMarkerNeedsItsTestOwners() throws IOException {
        // The plan had nothing for the task, and the task did not run.
        assertEquals(Map.of(), read(null));
        reports = directory.resolve("none");
        assertEquals(Map.of(), read(null));
        // A marker: the task finished, also if it found no test.
        List<String> missing = List.of(":test has no test owners (" + file + "). The task writes them each time it "
                + "runs for the gate or for a recording. Run the build again.");
        assertEquals(missing, refused("plan"));
        reports = directory.resolve("reports");
        report("p.ATest", "p.ATest", "one()");
        assertEquals(missing, refused("plan"));
        ledger.tests(List.of("p.ATest"), "one()", 1, 0, 0);
        assertEquals(List.of("p.ATest"), List.copyOf(results().keySet()));
        // Reports without a marker, with and without a file.
        List<String> unfinished = List.of(":test has test reports in " + reports + " and no execution marker, so it "
                + "did not finish, and nothing says which test classes these results belong to. Run the build again.");
        assertEquals(unfinished, refused(null));
        Files.delete(file);
        assertEquals(unfinished, refused(null));
    }

    /** One run writes the marker and the file. Whether that is the run of the plan is the question of the marker. */
    @Test
    void fileAndMarkerAreOfOneRun() throws IOException {
        ledger.write(file, ":test", "earlier plan");
        assertEquals(List.of(":test has test owners that are not usable (" + file + "): they belong to another run "
                + "than the execution marker of the task. Run the build again."), refused("plan"));
        assertEquals(Map.of(), read("earlier plan"));
    }

    @Test
    void resultWithoutAnyClassIsRefused() throws IOException {
        report("group", "group_checks", "ok");
        ledger.tests(List.of(), "ok", 1, 0, 0).write(file, ":test", "plan");
        assertEquals(List.of(":test ran 'ok' without a test class. The gate selects test classes, so it could neither "
                + "select nor miss it. Run such tests in a task that is not in testGate.testTasks."), refused("plan"));
    }

    /** What Gradle 9.9.4 wrote for {@code @RunWith(Suite.class)} with nothing but a specification of Spock 2.4. */
    @Test
    void suiteOfJUnit4WithoutATestThatItCanRunIsRefused() throws IOException {
        report("Gradle-Test-Run--test", "Gradle Test Run :test", "Empty4");
        ledger.tests(List.of("UnknownClass"), "Empty4", 1, 0, 0).write(file, ":test", "plan");
        List<String> expected = List.of(":test has a suite without results: suite 'Empty4' ran no recognizable tests. "
                + "Check its members and test engines. Use the JUnit Platform @Suite for Spock 2 specifications.");
        assertEquals(expected, refused("plan"));
        assertEquals(expected, assertThrows(TestOwnersException.class,
                () -> TestOwners.recorded(":test", reports, file, "plan")).problems());

        // Next to the results of other classes too.
        report("p.ATest", "p.ATest", "one()");
        ledger.tests(List.of("p.ATest"), "one()", 1, 0, 0).write(file, ":test", "plan");
        assertEquals(expected, refused("plan"));

        // Any other result without a known class is refused as before, whether the reports agree or not.
        String withoutClass = ":test ran 'Empty4' without a test class. The gate selects test classes, so it could "
                + "neither select nor miss it. Run such tests in a task that is not in testGate.testTasks.";
        Files.delete(reports.resolve("TEST-Gradle-Test-Run--test.xml"));
        assertEquals(List.of(withoutClass), refused("plan"));
        report("UnknownClass", "UnknownClass", "Empty4");
        assertEquals(List.of(withoutClass), refused("plan"));
    }

    private static final String EMPTY = "\"executed\": {}, \"skipped\": {}, \"failed\": {}, \"childless\": []";

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "[]",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\"}",
        "{\"schemaVersion\": 2, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": []}",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":other\", \"run\": \"plan\", \"results\": []}",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": 1, \"results\": []}",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": {}}",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": [], \"more\": 1}",
        "{\"schemaVersion\": 3, \"task\": \":test\", \"run\": \"plan\", \"results\": []}",
        "{\"schemaVersion\": 3, \"testJvms\": -1, \"task\": \":test\", \"run\": \"plan\", \"results\": []}",
        "{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"owners\": []}"})
    void malformedFileIsRefused(String content) throws IOException {
        requireUnusable(content);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"p.ATest\"",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"]}",
        "{\"method\": \"a\", \"classes\": \"p.ATest\", " + EMPTY + "}",
        "{\"method\": \"a\", \"classes\": [\" \"], " + EMPTY + "}",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"], " + EMPTY + "}, {\"method\": \"a\", \"classes\": [\"p.ATest\"], " + EMPTY + "}",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"], \"executed\": {\"a\": 0}, \"skipped\": {}, \"failed\": {}, \"childless\": []}",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"], \"executed\": {\"a\": -1}, \"skipped\": {}, \"failed\": {}, \"childless\": []}",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"], \"executed\": {\"a\": 1}, \"skipped\": {}, \"failed\": {\"a\": 2},"
                + " \"childless\": []}",
        "{\"method\": \"a\", \"classes\": [\"p.ATest\"], \"executed\": {}, \"skipped\": {\"a\": 1}, \"failed\": {\"a\": 1},"
                + " \"childless\": []}"})
    void malformedEntryIsRefused(String entries) throws IOException {
        requireUnusable("{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": [" + entries
                + "]}");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"name\": \"a\", \"executed\": 1, \"skipped\": 0, \"failed\": 0}",
        "{\"name\": \"a\", \"descriptor\": \"a()\", \"executed\": 0, \"skipped\": 0, \"failed\": 0}",
        "{\"name\": \"a\", \"descriptor\": \"a()\", \"executed\": 0, \"skipped\": 1, \"failed\": 1}",
        "{\"name\": \"a\", \"descriptor\": \"a()\", \"executed\": 1, \"skipped\": 0, \"failed\": 0}, "
                + "{\"name\": \"a\", \"descriptor\": \"a()\", \"executed\": 0, \"skipped\": 1, \"failed\": 0}"})
    void malformedChildlessRowIsRefused(String rows) throws IOException {
        requireUnusable("{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": [{\"method\": \"a\", \"classes\": "
                + "[\"p.ATest\"], \"executed\": {}, \"skipped\": {}, \"failed\": {}, \"childless\": [" + rows + "]}]}");
    }

    /** Only a test JVM has results. */
    @Test
    void resultsWithoutATestJvmAreRefused() throws IOException {
        report("p.ATest", "p.ATest", "one()");
        ledger.tests(List.of("p.ATest"), "one()", 1, 0, 0);
        assertEquals(1, results().size());
        ledger.testJvms(0).write(file, ":test", "plan");
        assertEquals(List.of(":test has test owners that are not usable (" + file + "): they have results and no test "
                + "JVM. Run the build again."), refused("plan"));
    }

    /** Two names that become one, whose sum is more than an int. */
    @Test
    void sumsThatAreTooLargeAreRefused() throws IOException {
        requireUnusable("{\"schemaVersion\": 3, \"testJvms\": 1, \"task\": \":test\", \"run\": \"plan\", \"results\": [{\"method\": \"a\", \"classes\": "
                + "[\"p.ATest\"], \"executed\": {\"p.Row@1fa3c9\": 2147483647, \"p.Row@1fa3ca\": 2147483647}, "
                + "\"skipped\": {}, \"failed\": {}, \"childless\": []}]}");
    }

    private void requireUnusable(String content) throws IOException {
        Files.writeString(file, content);
        List<String> problems = refused("plan");
        assertEquals(1, problems.size());
        assertTrue(problems.getFirst().startsWith(":test has test owners that are not usable (" + file + "): ")
                && problems.getFirst().endsWith(". Run the build again."), problems::toString);
    }

    @Test
    void topLevelClassIsThePartBeforeTheFirstDollarSign() {
        assertEquals("p.Base", TestOwners.topLevel("p.Base$Cases$Inner"));
        assertEquals("p.Base", TestOwners.topLevel("p.Base"));
        assertEquals("p.$Base", TestOwners.topLevel("p.$Base$Cases"));
        assertEquals("Base", TestOwners.topLevel("Base$Cases"));
    }

    private SortedMap<String, TestCounts> recorded() throws IOException {
        ledger.write(file, ":test", "plan");
        return TestOwners.recorded(":test", reports, file, "plan").counts();
    }

    /** A recording ends only if no test failed for good, so what failed has passed in a retry. */
    @Test
    void attemptsOfARecordingAreNoTests() throws IOException {
        report("p.FlakyTest", "p.FlakyTest", "steady()", "!flaky()", "!flaky()", "flaky()", "!shown", "shown",
                "?off()");
        report("p.OtherTest", "p.OtherTest", "[1] x", "[1] x");
        ledger.tests(List.of("p.FlakyTest"), "steady()", 1, 0, 0).tests(List.of("p.FlakyTest"), "flaky()", 3, 0, 2)
                .childless(List.of("p.FlakyTest"), "shown", "factory()", 2, 0, 1)
                .tests(List.of("p.FlakyTest"), "off()", 0, 1, 0).tests(List.of("p.OtherTest"), "[1] x", 2, 0, 0);
        TestCounts other = counts(2, 0, 0, Map.of("p.OtherTest", Map.of("[1] x", 2)), Map.of());
        assertEquals(Map.of("p.FlakyTest", counts(4, 1, 0, Map.of("p.FlakyTest", Map.of("steady()", 1, "flaky()", 1,
                "factory()", 1)), Map.of("p.FlakyTest", Map.of("off()", 1))), "p.OtherTest", other), recorded());
        // The gate lets a task go on after a failure, so there the last result says nothing about the others.
        assertEquals(3, results().get("p.FlakyTest").failed());
        assertEquals(3, results().get("p.FlakyTest").methods().get("p.FlakyTest").get("flaky()"));
    }

    /** A test that never passed has failed, whatever let the task go on. */
    @Test
    void recordedTestWithoutASuccessHasFailed() throws IOException {
        report("p.FlakyTest", "p.FlakyTest", "!never()", "!never()", "!aborts()", "?aborts()");
        ledger.tests(List.of("p.FlakyTest"), "never()", 2, 0, 2).tests(List.of("p.FlakyTest"), "aborts()", 1, 1, 1);
        assertEquals(3, recorded().get("p.FlakyTest").failed());
    }

    /** A retry repeats a method with all its invocations, and a nested class for each class that inherits it. */
    @Test
    void repeatedTestsNextToAnAttemptAreNoBaseline() throws IOException {
        report("p.FlakyTest", "p.FlakyTest", "[1] x", "![2] y", "[1] x", "[2] y");
        ledger.tests(List.of("p.FlakyTest"), "[1] x", 2, 0, 0).tests(List.of("p.FlakyTest"), "[2] y", 2, 0, 1);
        String repeated = " A retry also repeats tests that passed, so nothing says how many tests have this name. "
                + "Record the baseline again.";
        TestOwnersException e = assertThrows(TestOwnersException.class, this::recorded);
        assertEquals(List.of(":test ran '[1] x' of p.FlakyTest 2 times, and a test of this class failed before it "
                + "passed." + repeated), e.problems());

        Files.delete(reports.resolve("TEST-p.FlakyTest.xml"));
        ledger = new Ledger();
        report(NESTED, NESTED, "!a()", "a()", "a()", "a()");
        ledger.tests(FIRST, "a()", 2, 0, 1).tests(SECOND, "a()", 2, 0, 0);
        e = assertThrows(TestOwnersException.class, this::recorded);
        assertEquals(List.of(":test ran 'a()' of p.Base$Cases 2 times, and a test of this class failed before it "
                + "passed." + repeated), e.problems());
    }
}
