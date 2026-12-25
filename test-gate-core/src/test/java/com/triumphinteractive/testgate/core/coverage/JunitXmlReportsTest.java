package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The documents have the form that Gradle 9 writes for Jupiter 6 and Spock 2.4. */
class JunitXmlReportsTest {

    @TempDir
    Path directory;

    @Test
    void nestedClassesCountForTheirTopLevelClass() throws IOException {
        report("p.FirstTest", """
                <testsuite name="p.FirstTest" tests="4" skipped="0" failures="0" errors="0" time="0.05">
                  <properties/>
                  <testcase name="[1] 1" classname="p.FirstTest" time="0.011"/>
                  <testcase name="[2] 22" classname="p.FirstTest" time="0.001"/>
                  <testcase name="test()" classname="p.FirstTest" time="0.002"/>
                  <testcase name="shows p.Row@1fa3c" classname="p.FirstTest" time="0.002"/>
                  <system-out><![CDATA[<failure/>]]></system-out>
                </testsuite>
                """);
        report("p.FirstTest$Inner", """
                <testsuite name="p.FirstTest$Inner" tests="1" skipped="0" failures="0" errors="0" time="0.003">
                  <testcase name="test()" classname="p.FirstTest$Inner" time="0.001"/>
                </testsuite>
                """);
        Files.writeString(directory.resolve("other.xml"), "not a report");

        assertEquals(Map.of("p.FirstTest", counts(5, 0, 0, Map.of(
                "p.FirstTest", Map.of("[1] 1", 1, "[2] 22", 1, "test()", 1, "shows p.Row#", 1),
                "p.FirstTest$Inner", Map.of("test()", 1)), Map.of())),
                read(directory));
    }

    @Test
    void numbersInNamesTellTestsApart() throws IOException {
        report("p.FirstSpec", """
                <testsuite name="p.FirstSpec" tests="3" skipped="0" failures="0" errors="0" time="0.356">
                  <testcase name="a feature" classname="p.FirstSpec" time="0.058"/>
                  <testcase name="iteration 1" classname="p.FirstSpec" time="0.006"/>
                  <testcase name="iteration 22" classname="p.FirstSpec" time="0.001"/>
                </testsuite>
                """);
        assertEquals(Map.of("p.FirstSpec", counts(3, 0, 0,
                Map.of("p.FirstSpec", Map.of("a feature", 1, "iteration 1", 1, "iteration 22", 1)), Map.of())),
                read(directory));
    }

    @ParameterizedTest
    @CsvSource({
        "case1(), case1()",
        "a feature [x: 1; #12], a feature [x: 1; #12]",
        "test(int)[3], test(int)[3]",
        "[3] value, [3] value",
        "[I@1fa3c, [I#",
        "[[I@1fa3c2b, [[I#",
        "p.Row@1fa3c and p.q.Row$A@2bbbb, p.Row# and p.q.Row$A#",
        "[Lp.Row;@1fa3c, [Lp.Row;#",
        "me@example.org, me@example.org",
        "order [item#12], order [item#12]",
        "item@12345, item@12345",
        "p.item@12, p.item@12",
        "p.item@1234, p.item@1234",
        "p.item@01234, p.item@01234",
        "p.item@123456789, p.item@123456789",
        "jane.doe@12345.example, jane.doe@12345.example",
        "jane.doe@12345-a, jane.doe@12345-a",
        "p.Row@1fa3c: x, p.Row@1fa3c: x",
        "'[p.Row@1fa3c, p.Row@2bbbb]', '[p.Row#, p.Row#]'",
        "{a=p.Row@1fa3c}(p.Row@2bbbb), {a=p.Row#}(p.Row#)",
        "a [1] b, a [1] b"
    })
    void onlyIdentityHashCodesAreReplaced(String name, String expected) {
        assertEquals(expected, JunitXmlReports.normalize(name));
    }

    @Test
    void failuresAndSkipsAreCountedOncePerTest() throws IOException {
        report("p.CrashTest", """
                <testsuite name="A &lt;nice&gt; name" tests="4" skipped="1" failures="3" errors="0">
                  <testcase name="aborted()" classname="p.CrashTest"><skipped message="m" type="t">m</skipped></testcase>
                  <testcase name="bad()" classname="p.CrashTest"><failure message="no"/><failure message="too"/></testcase>
                  <testcase name="error()" classname="p.CrashTest"><error/></testcase>
                  <testcase name="initializationError" classname="p.CrashTest"><failure/></testcase>
                </testsuite>
                """);
        assertEquals(Map.of("p.CrashTest", counts(4, 1, 3,
                Map.of("p.CrashTest", Map.of("bad()", 1, "error()", 1, "initializationError", 1)),
                Map.of("p.CrashTest", Map.of("aborted()", 1)))),
                read(directory));
    }

    @Test
    void errorsOutsideOfATestAreFailures() throws IOException {
        report("all", """
                <testsuites>
                  <testsuite name="p.OneTest" tests="0" errors="1"/>
                  <testsuite name="p.TwoTest" tests="0" errors="1"><error message="x"/></testsuite>
                </testsuites>
                """);
        assertEquals(Map.of("p.OneTest", counts(0, 0, 1, Map.of(), Map.of()), "p.TwoTest", counts(0, 0, 1, Map.of(), Map.of())),
                read(directory));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><testsuite name='&e;'/>",
        "<testsuite name='p.A'><testcase name='a' classname='p.A'/>",
        "<html/>",
        "<testsuite name='p.A'><testcase classname='p.A'/></testsuite>",
        "<testsuite name='p.A' failures='many'/>",
        ""})
    void everythingElseIsRejected(String document) throws IOException {
        report("p.A", document);
        assertThrows(IOException.class, () -> read(directory));
    }

    @Test
    void aMissingDirectoryIsAnError() {
        assertThrows(NoSuchFileException.class, () -> read(directory.resolve("missing")));
    }

    /**
     * The files that Gradle 9.9.4 wrote for two test classes that inherit {@code Cases} from the abstract class
     * {@code p.Base}, without the time and the host. Gradle 9.0.0 writes both test cases into one file.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void inheritedNestedClassCountsForTheTestClassesThatRanIt(boolean filePerRun) throws IOException {
        String run = """
                  <testcase name="inherited()" classname="p.Base$Cases" time="0.001"/>
                """;
        String document = """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="p.Base$Cases" tests="%d" skipped="0" failures="0" errors="0" time="0.004">
                  <properties/>
                %s  <system-out><![CDATA[]]></system-out>
                  <system-err><![CDATA[]]></system-err>
                </testsuite>
                """;
        if (filePerRun) {
            report("p.Base$Cases-1", document.formatted(1, run));
            report("p.Base$Cases-2", document.formatted(1, run));
        } else {
            report("p.Base$Cases", document.formatted(2, run + run));
        }
        report("p.FirstTest", """
                <testsuite name="p.FirstTest" tests="1" skipped="0" failures="0" errors="0" time="0.05">
                  <testcase name="own()" classname="p.FirstTest" time="0.011"/>
                </testsuite>
                """);
        GraphFixture graph = new GraphFixture().test(":test", "p/FirstTest").test(":test", "p/SecondTest")
                .test(":test", "p/ThirdTest").put("p/Base$Cases", "src/test/java/p/Base.java", true);
        for (String test : List.of("p.FirstTest", "p.SecondTest")) {
            graph.edge(NodeIds.testNode(test), NodeIds.classNode("p/Base$Cases"), "test");
        }
        TestCounts nested = counts(2, 0, 0, Map.of("p.Base$Cases", Map.of("inherited()", 2)), Map.of());
        TestCounts withOwn = counts(3, 0, 0, Map.of("p.Base$Cases", Map.of("inherited()", 2),
                "p.FirstTest", Map.of("own()", 1)), Map.of());
        TestCounts own = counts(1, 0, 0, Map.of("p.FirstTest", Map.of("own()", 1)), Map.of());

        // Both ran: the results are those of the two together.
        assertEquals(Map.of("p.FirstTest", withOwn, "p.SecondTest", nested), JunitXmlReports.read(directory, ":test",
                new ReportOwners(graph.data(null), graph.tests)));
        // A class that did not run has no part in them, and neither has one that does not inherit the nested class.
        assertEquals(Map.of("p.FirstTest", withOwn), JunitXmlReports.read(directory, ":test",
                new ReportOwners(graph.data(null), Map.of(":test", Set.of("p.FirstTest", "p.ThirdTest")))));
        // Nothing explains the results: they count for the top-level class, which nothing knows as a test.
        assertEquals(Map.of("p.FirstTest", own, "p.Base", nested), JunitXmlReports.read(directory, ":test",
                new ReportOwners(graph.data(null), Map.of(":test", Set.of("p.ThirdTest")))));
        assertEquals(Map.of("p.FirstTest", own, "p.Base", nested), JunitXmlReports.read(directory, ":other",
                new ReportOwners(graph.data(null), graph.tests)));
    }

    private static SortedMap<String, TestCounts> read(Path directory) throws IOException {
        return JunitXmlReports.read(directory, ":test", new ReportOwners(new GraphFixture().data(null), Map.of()));
    }

    private void report(String name, String content) throws IOException {
        Files.writeString(directory.resolve("TEST-" + name + ".xml"), content);
    }

    private static TestCounts counts(int tests, int skipped, int failed,
            Map<String, Map<String, Integer>> methods, Map<String, Map<String, Integer>> skippedMethods) {
        return new TestCounts(tests, skipped, failed, sorted(methods), sorted(skippedMethods));
    }

    private static SortedMap<String, SortedMap<String, Integer>> sorted(Map<String, Map<String, Integer>> counts) {
        SortedMap<String, SortedMap<String, Integer>> result = new TreeMap<>();
        counts.forEach((className, names) -> result.put(className, new TreeMap<>(names)));
        return result;
    }
}
