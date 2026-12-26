package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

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

    /** Every specification reaches a class before the test platform reports its start, or before its first feature. */
    private void recordSpecifications(String script) throws Exception {
        project = RealEngineResultsTest.project(directory, "id 'groovy'", """
                dependencies {
                    testImplementation 'org.junit.platform:junit-platform-suite'
                    testImplementation 'org.spockframework:spock-core:2.4-groovy-5.0'
                }
                """ + script);
        project.write("src/test/groovy/demo/WordSpec.groovy", """
                package demo
                class WordSpec extends spock.lang.Specification {
                    @spock.lang.Shared
                    def said = Class.forName(['demo', 'Word'].join('.')).getConstructor().newInstance().say()
                    def "says"() { expect: said.length() == 4 }
                }
                """);
        project.write("src/test/groovy/demo/StepSpec.groovy", """
                package demo
                @spock.lang.Stepwise
                class StepSpec extends spock.lang.Specification {
                    @spock.lang.Shared
                    def count
                    def setupSpec() {
                        count = Class.forName(['demo', 'Count'].join('.')).getConstructor().newInstance()
                    }
                    def "first"() { expect: count.of('a') == 1 }
                    def "second"() { expect: count.of('ab') == 2 }
                }
                """);
        project.write("src/test/groovy/demo/SpecSuite.groovy", """
                package demo
                import org.junit.platform.suite.api.*
                @Suite
                @SelectClasses([WordSpec, StepSpec, CountTest])
                @IncludeClassNamePatterns('.*')
                class SpecSuite { }
                """);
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
        assertReceiptIsAccepted("SCOPED");
    }

    private void assertReceiptIsAccepted(String decision) throws Exception {
        assertTrue(project.passed());
        RealEngineClassPathTest.commit(directory);
        project.run(VERIFY);
        BuildResult check = project.run("testGateCheckReceipt");
        assertTrue(check.getOutput().contains("Receipt accepted: PASSED, mode authoritative, commit "
                + project.json(SELECTION).get("headCommit") + ", decision " + decision), check.getOutput());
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

        // Only the explicit suite membership is gone. Both members still run on their own.
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("word"));
        project.write("src/test/java/demo/WordSuite.java", "package demo;\n"
                + kind.suite.replace(", CountTest.class", "") + "public class WordSuite { }\n");
        BuildResult changed = project.run(VERIFY);
        assertTrue(changed.getOutput().contains("removed demo.CountTest from the member list of demo.WordSuite"),
                changed.getOutput());
        assertReceiptIsAccepted("FULL");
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

    /** Spock runs the initializers of shared fields before the platform reports the start of the specification. */
    @Test
    void specificationThatAlsoRunsOnItsOwnIsSelectedInBothWays() throws Exception {
        recordSpecifications("test { useJUnitPlatform() }\n");
        assertEquals(Set.of("demo.CountTest", "demo.SpecSuite", "demo.StepSpec", "demo.WordSpec"), recorded());

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.runTwice(VERIFY);
        assertSelected("demo.SpecSuite", "demo.WordSpec");
        assertEquals("DEPENDENCY_CHANGED", RealEngineResultsTest.reason(project, "demo.SpecSuite"));
        assertEquals("DEPENDENCY_CHANGED", RealEngineResultsTest.reason(project, "demo.WordSpec"));
        assertEquals(Set.of("demo.SpecSuite > demo.WordSpec | says 1/0/0",
                "demo.SpecSuite > demo.StepSpec | first 1/0/0",
                "demo.SpecSuite > demo.StepSpec | second 1/0/0", "demo.SpecSuite > demo.CountTest | counts() 1/0/0",
                "demo.WordSpec | says 1/0/0"), rows());
        assertReceiptIsAccepted();

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("words"));
        BuildResult red = project.fail(VERIFY);
        assertSelected("demo.SpecSuite", "demo.WordSpec");
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.SpecSuite failed in :test."), red.getOutput());
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordSpec failed in :test."), red.getOutput());
        assertFalse(project.passed());
    }

    @Test
    void suiteRunsSpecificationsThatDoNotRunOnTheirOwn() throws Exception {
        recordSpecifications("test { useJUnitPlatform(); include '**/*Suite.class' }\n");
        assertEquals(Set.of("demo.SpecSuite"), recorded());

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.runTwice(VERIFY);
        assertSelected("demo.SpecSuite");
        assertReceiptIsAccepted();

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("words"));
        BuildResult red = project.fail(VERIFY);
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.SpecSuite failed in :test."), red.getOutput());
        assertFalse(red.getOutput().contains("TEST_FAILED: demo.WordSpec"), red.getOutput());
        assertFalse(project.passed());
    }

    @Test
    void deletingTheOnlySuiteDoesNotDeleteTheMembers() throws Exception {
        record(Kind.PLATFORM, "test { useJUnitPlatform(); exclude '**/WordTest.class' }\n");
        Files.delete(directory.resolve("src/test/java/demo/WordSuite.java"));
        String output = project.fail(VERIFY).getOutput();
        assertTrue(output.contains("FEWER_TESTS: demo.WordTest (run by demo.WordSuite) lost its runner"), output);
        Files.delete(directory.resolve(RealEngineResultsTest.WORD_TEST));
        project.run(VERIFY);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyAChangeOfTheMemberCanRemoveItsTests(boolean byPackage) throws Exception {
        project = RealEngineResultsTest.project(directory, "", """
                dependencies { testImplementation 'org.junit.platform:junit-platform-suite' }
                test { useJUnitPlatform(); include '**/WordSuite.class' }
                """);
        String path = "src/test/java/demo/WordSuite.java";
        String suite = "package demo;\nimport org.junit.platform.suite.api.*;\n@Suite\n"
                + (byPackage ? "@SelectPackages(\"demo\")" : "@SelectClasses({WordTest.class, CountTest.class})")
                + "\npublic class WordSuite {}\n";
        String order = "@org.junit.jupiter.api.Tag(\"slow\") @org.junit.jupiter.api.Test public void order() {}";
        project.write(path, suite);
        project.write(RealEngineResultsTest.WORD_TEST, Kind.PLATFORM.says(order));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        project.write(path, suite.replace("@Suite", "@Suite @ExcludeTags(\"slow\")"));
        BuildResult filtered = project.fail(VERIFY);
        String member = "demo.WordTest (run by demo.WordSuite)";
        assertTrue(filtered.getOutput().contains("FEWER_TESTS: " + member + " ran 'order()' 0"), filtered.getOutput());

        if (!byPackage) {
            project.write(path, suite.replace("WordTest.class, ", ""));
            String lost = project.fail(VERIFY).getOutput();
            assertTrue(lost.contains("lost its runner"), lost);
        }
        project.write(path, suite);
        for (String replacement : List.of("", order.replace("order()", "request()"))) {
            project.write(RealEngineResultsTest.WORD_TEST, Kind.PLATFORM.says(replacement));
            BuildResult removed = project.run(VERIFY);
            assertTrue(removed.getOutput().contains("removed 'order()' of " + member), removed.getOutput());
        }
        Files.delete(directory.resolve(RealEngineResultsTest.WORD_TEST));
        if (!byPackage) {
            project.write(path, suite.replace("WordTest.class, ", ""));
        }
        BuildResult deleted = project.run(VERIFY);
        assertTrue(deleted.getOutput().contains("removed 'says()' of " + member), deleted.getOutput());
        assertTrue(project.passed());
    }
}
