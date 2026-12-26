package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A suite class with the published plugin, the real engine, and the real recorder: all three have to take the suite
 * for the test class that ran what its members did in it.
 *
 * <p>WordTest reaches Word by a name that it puts together while it runs, so only the recording leads from an edit of
 * Word to a test class.
 */
class RealEngineSuitesTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";

    /** The two kinds of suites. */
    enum Kind {
        PLATFORM("org.junit.jupiter.api.Test", "()", """
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses({WordTest.class, CountTest.class})
                """),
        JUNIT_4("org.junit.Test", "", """
                @org.junit.runner.RunWith(org.junit.runners.Suite.class)
                @org.junit.runners.Suite.SuiteClasses({WordTest.class, CountTest.class})
                """);

        private final String annotation;
        /** What a report has after the name of a method. */
        private final String suffix;
        private final String suite;

        Kind(String annotation, String suffix, String suite) {
            this.annotation = annotation;
            this.suffix = suffix;
            this.suite = suite;
        }

        String says(String moreTests) {
            return """
                    package demo;
                    public class WordTest {
                        @%1$s
                        public void says() throws Exception {
                            Object word = Class.forName(String.join(".", "demo", "Word")).getConstructor().newInstance();
                            Object said = word.getClass().getMethod("say").invoke(word);
                            org.junit.jupiter.api.Assertions.assertEquals(4, said.toString().length());
                        }
                        %2$s
                    }
                    """.formatted(annotation, moreTests);
        }

        String row(String chain, String method) {
            return chain + " | " + method + suffix + " 1/0/0";
        }
    }

    @TempDir
    Path directory;
    private TestProject project;

    private void record(Kind kind, String script) throws Exception {
        project = RealEngineResultsTest.project(directory, "", """
                dependencies {
                    testImplementation 'org.junit.platform:junit-platform-suite'
                    testImplementation 'junit:junit:4.13.2'
                    testRuntimeOnly 'org.junit.vintage:junit-vintage-engine'
                }
                """ + script);
        project.write(RealEngineResultsTest.WORD_TEST, kind.says(""));
        project.write("src/test/java/demo/CountTest.java", """
                package demo;
                public class CountTest {
                    @%s
                    public void counts() { org.junit.jupiter.api.Assertions.assertEquals(2, new Count().of("ab")); }
                }
                """.formatted(kind.annotation));
        project.write("src/test/java/demo/WordSuite.java", "package demo;\n" + kind.suite
                + "public class WordSuite { }\n");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY);
        assertSelected();
    }

    private void assertSelected(String... tests) {
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of(tests)), project.json(SELECTION).get("selectedTests"));
        assertTrue(project.passed() || tests.length > 0);
    }

    private Set<?> recorded() {
        Map<?, ?> inventory = (Map<?, ?>) project.json(".test-gate/baseline/coverage.json").get("inventory");
        return ((Map<?, ?>) inventory.get(":test")).keySet();
    }

    private Set<String> rows() {
        return TestLedger.rows(project, "", "test", false);
    }

    private void assertReceiptIsAccepted() throws Exception {
        assertTrue(project.passed());
        RealEngineClassPathTest.commit(directory);
        project.run(VERIFY);
        BuildResult check = project.run("testGateCheckReceipt");
        assertTrue(check.getOutput().contains("Receipt accepted: PASSED, mode authoritative, commit "
                + project.json(SELECTION).get("headCommit") + ", decision SCOPED"), check.getOutput());
    }

    /** Gradle finds the suite and its members, so each member runs on its own and in the suite. */
    @ParameterizedTest
    @EnumSource
    void memberThatAlsoRunsOnItsOwnIsSelectedInBothWays(Kind kind) throws Exception {
        record(kind, "test { useJUnitPlatform() }\n");
        assertEquals(Set.of("demo.CountTest", "demo.WordSuite", "demo.WordTest"), recorded());

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.runTwice(VERIFY);
        assertSelected("demo.WordSuite", "demo.WordTest");
        assertEquals("DEPENDENCY_CHANGED", RealEngineResultsTest.reason(project, "demo.WordSuite"));
        assertEquals("DEPENDENCY_CHANGED", RealEngineResultsTest.reason(project, "demo.WordTest"));
        assertEquals(Set.of(kind.row("demo.WordSuite > demo.WordTest", "says"),
                kind.row("demo.WordSuite > demo.CountTest", "counts"), kind.row("demo.WordTest", "says")), rows());
        assertReceiptIsAccepted();

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("words"));
        BuildResult red = project.fail(VERIFY);
        assertSelected("demo.WordSuite", "demo.WordTest");
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordSuite failed in :test."), red.getOutput());
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordTest failed in :test."), red.getOutput());
        assertFalse(project.passed());
    }

    /** The task takes only suites, so whatever a member class does is a result of its suite. */
    @ParameterizedTest
    @EnumSource
    void suiteRunsMembersThatDoNotRunOnTheirOwn(Kind kind) throws Exception {
        record(kind, "test { useJUnitPlatform(); include '**/*Suite.class' }\n");
        assertEquals(Set.of("demo.WordSuite"), recorded());

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.runTwice(VERIFY);
        assertSelected("demo.WordSuite");
        Set<String> all = Set.of(kind.row("demo.WordSuite > demo.WordTest", "says"),
                kind.row("demo.WordSuite > demo.CountTest", "counts"));
        assertEquals(all, rows());
        assertReceiptIsAccepted();

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("words"));
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordSuite failed in :test."), red.getOutput());
        assertFalse(red.getOutput().contains("TEST_FAILED: demo.WordTest"), red.getOutput());
        assertFalse(project.passed());
    }
}
