package com.triumphinteractive.testgate.core.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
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

        assertEquals(Map.of("p.FirstTest", counts(5, 0, 0, Map.of("[#] #", 2, "test()", 2, "shows p.Row#", 1))),
                JunitXmlReports.read(directory));
    }

    @Test
    void spockIterationsShareAName() throws IOException {
        report("p.FirstSpec", """
                <testsuite name="p.FirstSpec" tests="3" skipped="0" failures="0" errors="0" time="0.356">
                  <testcase name="a feature" classname="p.FirstSpec" time="0.058"/>
                  <testcase name="iteration 1" classname="p.FirstSpec" time="0.006"/>
                  <testcase name="iteration 22" classname="p.FirstSpec" time="0.001"/>
                </testsuite>
                """);
        assertEquals(Map.of("p.FirstSpec", counts(3, 0, 0, Map.of("a feature", 1, "iteration #", 2))),
                JunitXmlReports.read(directory));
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
                Map.of("aborted()", 1, "bad()", 1, "error()", 1, "initializationError", 1))),
                JunitXmlReports.read(directory));
    }

    @Test
    void errorsOutsideOfATestAreFailures() throws IOException {
        report("all", """
                <testsuites>
                  <testsuite name="p.OneTest" tests="0" errors="1"/>
                  <testsuite name="p.TwoTest" tests="0" errors="1"><error message="x"/></testsuite>
                </testsuites>
                """);
        assertEquals(Map.of("p.OneTest", counts(0, 0, 1, Map.of()), "p.TwoTest", counts(0, 0, 1, Map.of())),
                JunitXmlReports.read(directory));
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
        assertThrows(IOException.class, () -> JunitXmlReports.read(directory));
    }

    @Test
    void aMissingDirectoryIsAnError() {
        assertThrows(NoSuchFileException.class, () -> JunitXmlReports.read(directory.resolve("missing")));
    }

    private void report(String name, String content) throws IOException {
        Files.writeString(directory.resolve("TEST-" + name + ".xml"), content);
    }

    private static TestCounts counts(int tests, int skipped, int failed, Map<String, Integer> methods) {
        return new TestCounts(tests, skipped, failed, new TreeMap<>(methods));
    }
}
