package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Results that a test task of Gradle writes under another name or in another task than the test class of the
 * baseline, with the published plugin, the real engine, and the real recorder: the reports are those of Gradle, and
 * the engine has to find the test classes of the recording and of the plan in them.
 */
class RealEngineResultsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String CHECK = "testGateCheckReceipt";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String SELECTION = "build/test-gate/selection.json";
    private static final String COVERAGE = ".test-gate/baseline/coverage.json";
    static final String WORD = "src/main/java/demo/Word.java";
    private static final String COUNT = "src/main/java/demo/Count.java";
    static final String WORD_TEST = "src/test/java/demo/WordTest.java";
    private static final String NESTED = "demo.Base$Cases";

    @TempDir
    Path directory;

    static String word(String result) {
        return """
                package demo;
                public class Word {
                    public String say() { return "%s"; }
                }
                """.formatted(result);
    }

    /** A Java project with two production classes and a test of the second one. The baseline stays untracked. */
    private TestProject project(String script) throws Exception {
        return project(directory, "", script);
    }

    /** The same with one more plugin. */
    static TestProject project(Path directory, String plugin, String script) throws Exception {
        String repository = "maven { url = uri('" + Path.of(System.getProperty("testgate.mavenRepo")).toUri() + "') }";
        Files.writeString(directory.resolve("settings.gradle"), """
                pluginManagement { repositories { %s; gradlePluginPortal(); mavenCentral() } }
                rootProject.name = 'results'
                """.formatted(repository));
        TestProject project = TestProject.published(directory);
        project.write("build.gradle", """
                plugins {
                    id 'java-library'
                    id 'com.triumphinteractive.test-gate' version '%s'
                    %s
                }
                java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                repositories { %s; mavenCentral() }
                dependencies {
                    testImplementation platform('org.junit:junit-bom:%s')
                    testImplementation 'org.junit.jupiter:junit-jupiter'
                    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
                }
                """.formatted(TestProject.VERSION, plugin, repository, System.getProperty("testgate.junit")) + script);
        project.write(".gitignore", "build/\n.gradle/\n");
        project.write(WORD, word("word"));
        project.write(COUNT, """
                package demo;
                public class Count {
                    public int of(String text) { return text.length(); }
                }
                """);
        project.write("src/test/java/demo/CountTest.java", """
                package demo;
                class CountTest {
                    @org.junit.jupiter.api.Test
                    void counts() { org.junit.jupiter.api.Assertions.assertEquals(2, new Count().of("ab")); }
                }
                """);
        return project;
    }

    static Object reason(TestProject project, String test) {
        return ((Map<?, ?>) ((Map<?, ?>) project.json(SELECTION).get("testReasons")).get(test)).get("code");
    }

    /**
     * Two test classes inherit a nested class from their base class, and one of them has no test of its own. Gradle
     * reports the nested class as it is declared, once for each of them, and writes no file for the class without a
     * test of its own. The recording is accepted, an edit that only one of the two ran selects that one alone, and the
     * run has a receipt.
     *
     * <p>WordTest reaches Word by a name that it puts together while it runs. With a reference in its source the
     * graph selects both classes, as subclasses of one class.
     */
    @Test
    void inheritedNestedClassOfTwoTestClassesIsRecordedSelectedAndVerified() throws Exception {
        TestProject project = project("test { useJUnitPlatform() }\n");
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class Base {
                    @Nested
                    class Cases {
                        @Test
                        void inherited() { org.junit.jupiter.api.Assertions.assertEquals(2, new Count().of("ab")); }
                    }
                }
                """);
        project.write(WORD_TEST, """
                package demo;
                class WordTest extends Base {
                    @org.junit.jupiter.api.Test
                    void says() throws Exception {
                        Object word = Class.forName(String.join(".", "demo", "Word")).getConstructor().newInstance();
                        Object said = word.getClass().getMethod("say").invoke(word);
                        org.junit.jupiter.api.Assertions.assertEquals(4, said.toString().length());
                    }
                }
                """);
        project.write("src/test/java/demo/PlainTest.java", """
                package demo;
                class PlainTest extends Base {
                }
                """);
        RealEngineClassPathTest.commit(directory);

        project.run(MERGE, COLLECT);
        Set<String> all = project.reports("test");
        assertTrue(all.stream().anyMatch(report -> report.startsWith(NESTED)), all.toString());
        assertFalse(all.contains("demo.PlainTest"), all.toString());
        assertFalse(all.contains("demo.Base"), all.toString());
        Map<?, ?> inventory = (Map<?, ?>) ((Map<?, ?>) project.json(COVERAGE).get("inventory")).get(":test");
        // The recording is accepted, with the class that has no report of its own. How the results of the nested
        // class are counted for the two classes is the business of the engine and of its tests.
        assertEquals(Set.of("demo.CountTest", "demo.PlainTest", "demo.WordTest"), inventory.keySet());

        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of()), project.json(SELECTION).get("selectedTests"));
        assertTrue(project.passed());

        // Only the recording knows that WordTest ran Word. PlainTest inherits the same nested class, but
        // its results are its own, so nothing has to run it, too.
        project.write(WORD, word("ward"));
        project.runTwice(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of("demo.WordTest")), project.json(SELECTION).get("selectedTests"));
        assertEquals("DEPENDENCY_CHANGED", reason(project, "demo.WordTest"));
        assertEquals(Set.of("demo.WordTest | says() 1/0/0", "demo.WordTest > demo.Base$Cases | inherited() 1/0/0"),
                TestLedger.rows(project, "", "test", false));
        assertTrue(project.passed());

        // A receipt speaks for a commit, so the edit is committed, and with it the baseline that it is compared with.
        RealEngineClassPathTest.commit(directory);
        project.run(VERIFY);
        assertEquals(Map.of(":test", List.of("demo.WordTest")), project.json(SELECTION).get("selectedTests"));
        assertTrue(project.run(CHECK).getOutput().contains("Receipt accepted: PASSED, mode authoritative, commit "
                + project.json(SELECTION).get("headCommit") + ", decision SCOPED"));

        // The gate is red for a test of the class that is selected for its own reason.
        project.write(WORD, word("words"));
        BuildResult red = project.fail(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertTrue(red.getOutput().contains("TEST_FAILED: demo.WordTest"), red.getOutput());
        assertFalse(project.passed());

        // The inherited test fails for each class that runs it, although all its reports have one name.
        project.write(WORD, word("ward"));
        project.write(COUNT, project.read(COUNT).replace("text.length()", "text.length() + 1"));
        BuildResult both = project.fail(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of("demo.CountTest", "demo.PlainTest", "demo.WordTest")),
                project.json(SELECTION).get("selectedTests"));
        for (String test : List.of("CountTest", "PlainTest", "WordTest")) {
            assertTrue(both.getOutput().contains("TEST_FAILED: demo." + test + " failed in :test."), both.getOutput());
        }
        assertFalse(project.passed());
    }

    /**
     * Two test tasks share their classes and split them by tag. A class that gets the tag of the other task has no
     * result in its task any more, and that is fine if the other task ran what the baseline has of it. The baseline
     * was recorded on a commit, so the plan can name the edit that explains the missing result.
     */
    @Test
    void classWhoseTagMovesItToAnotherTaskNeedsNoResultInItsOldTask() throws Exception {
        TestProject project = project("""
                test { useJUnitPlatform { excludeTags 'slow' } }
                tasks.register('slowTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform { includeTags 'slow' }
                }
                testGate.testTasks = ['test', 'slowTest']
                testGate.policy.alwaysFullRun.enforceAppendOnlyTestEdits = true
                """);
        String wordTest = """
                package demo;
                %s
                class WordTest {
                    @org.junit.jupiter.api.Test
                    void %s() { org.junit.jupiter.api.Assertions.assertEquals("word", new Word().say()); }
                }
                """;
        project.write(WORD_TEST, wordTest.formatted("", "says"));
        project.write("src/test/java/demo/SlowTest.java", """
                package demo;
                @org.junit.jupiter.api.Tag("slow")
                class SlowTest {
                    @org.junit.jupiter.api.Test
                    void counts() { org.junit.jupiter.api.Assertions.assertEquals(3, new Count().of("abc")); }
                }
                """);
        RealEngineClassPathTest.commit(directory);

        project.run(MERGE, COLLECT);
        assertEquals(Set.of("demo.CountTest", "demo.WordTest"), project.reports("test"));
        assertEquals(Set.of("demo.SlowTest"), project.reports("slowTest"));
        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":slowTest", List.of(), ":test", List.of()), project.json(SELECTION).get("selectedTests"));

        // The class moves with another test name: the edit removed the test of the baseline, as it does in one task.
        project.write(WORD_TEST, wordTest.formatted("@org.junit.jupiter.api.Tag(\"slow\")", "speaks"));
        BuildResult renamed = project.run(VERIFY);
        assertEquals(List.of("TEST_WEAKENED"), RealEngineSelectionTest.codes(project, SELECTION));
        assertEquals(Set.of("demo.CountTest"), project.reports("test"));
        assertEquals(Set.of("demo.SlowTest", "demo.WordTest"), project.reports("slowTest"));
        assertTrue(renamed.getOutput().contains("Note: demo.WordTest did not run in :test"), renamed.getOutput());
        assertTrue(renamed.getOutput().contains("that its sources still have."), renamed.getOutput());

        // The class moves as it is.
        project.write(WORD_TEST, wordTest.formatted("@org.junit.jupiter.api.Tag(\"slow\")", "says"));
        BuildResult moved = project.run(VERIFY);
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        assertEquals(List.of("TEST_WEAKENED"), RealEngineSelectionTest.codes(project, SELECTION));
        assertEquals(Set.of("demo.CountTest"), project.reports("test"));
        assertEquals(Set.of("demo.SlowTest", "demo.WordTest"), project.reports("slowTest"));
        assertTrue(moved.getOutput().contains("Note: demo.WordTest"), moved.getOutput());
        assertTrue(project.passed());

        // A receipt speaks for a commit.
        RealEngineClassPathTest.commit(directory);
        project.run(VERIFY);
        assertEquals(List.of("TEST_WEAKENED"), RealEngineSelectionTest.codes(project, SELECTION));
        assertTrue(project.run(CHECK).getOutput().contains("Receipt accepted: PASSED, mode authoritative, commit "
                + project.json(SELECTION).get("headCommit") + ", decision FULL"));
    }

    /**
     * Two test tasks split their classes by tag, and a class of each inherits the same nested class. After a typing
     * error in the tag of one of them no task runs it. The other class still runs the nested class, in its task, and
     * the report does not say for whom: that run must not count for the class that did not run.
     */
    @Test
    void typingErrorInTheTagOfAClassThatInheritsANestedClassFailsTheGate() throws Exception {
        TestProject project = project("""
                test { useJUnitPlatform { includeTags 'fast' } }
                tasks.register('slowTest', Test) {
                    testClassesDirs = sourceSets.test.output.classesDirs
                    classpath = sourceSets.test.runtimeClasspath
                    useJUnitPlatform { includeTags 'slow' }
                }
                testGate.testTasks = ['test', 'slowTest']
                """);
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class Base {
                    @Nested
                    class Cases {
                        @Test
                        void inherited() { org.junit.jupiter.api.Assertions.assertEquals(2, new Count().of("ab")); }
                    }
                }
                """);
        String tagged = """
                package demo;
                @org.junit.jupiter.api.Tag("%s")
                class %s %s {
                    %s
                }
                """;
        String own = "@org.junit.jupiter.api.Test\n    void counts() { "
                + "org.junit.jupiter.api.Assertions.assertEquals(3, new Count().of(\"abc\")); }";
        project.write("src/test/java/demo/CountTest.java", tagged.formatted("fast", "CountTest", "", own));
        project.write("src/test/java/demo/FastTest.java", tagged.formatted("fast", "FastTest", "extends Base", own));
        project.write("src/test/java/demo/OtherSlowTest.java", tagged.formatted("slow", "OtherSlowTest", "", own));
        // The class has no test of its own, so only the nested class can show that it ran.
        String slowTest = "src/test/java/demo/SlowTest.java";
        project.write(slowTest, tagged.formatted("slow", "SlowTest", "extends Base", ""));
        RealEngineClassPathTest.commit(directory);

        project.run(MERGE, COLLECT);
        Set<String> fast = project.reports("test");
        Set<String> slow = project.reports("slowTest");
        assertTrue(fast.containsAll(Set.of("demo.CountTest", "demo.FastTest")), fast.toString());
        assertTrue(fast.stream().anyMatch(report -> report.startsWith(NESTED)), fast.toString());
        assertTrue(slow.contains("demo.OtherSlowTest"), slow.toString());
        assertTrue(slow.stream().anyMatch(report -> report.startsWith(NESTED)), slow.toString());
        assertFalse(slow.contains("demo.SlowTest"), slow.toString());

        project.write(slowTest, tagged.formatted("slwo", "SlowTest", "extends Base", ""));
        BuildResult lost = project.fail(VERIFY);
        // Nothing of the class is left in either task, whether the edit runs everything or not.
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertFalse(project.reports("slowTest").stream().anyMatch(report -> report.startsWith(NESTED)));
        assertTrue(lost.getOutput().contains("TEST_NOT_EXECUTED: demo.SlowTest"), lost.getOutput());
        assertFalse(project.passed());

        // With the tag of the baseline the same build passes.
        project.write(slowTest, tagged.formatted("slow", "SlowTest", "extends Base", ""));
        project.run(VERIFY);
        assertTrue(project.passed());
    }

    /**
     * A class whose only test is a factory without tests. Gradle 9.0.0 writes no report for it and 9.9.4 writes one,
     * and with both the class is recorded, selected, and verified.
     */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", ""})
    void classWithAnEmptyFactoryHasAResultWithoutAReport(String version) throws Exception {
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = project("test { useJUnitPlatform() }\n");
        if (!version.isEmpty()) {
            project.gradleVersion(version);
        }
        project.write(WORD_TEST, """
                package demo;
                class WordTest {
                    @org.junit.jupiter.api.TestFactory
                    java.util.List<org.junit.jupiter.api.DynamicTest> words() {
                        new Word().say();
                        return java.util.List.of();
                    }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        assertEquals(!version.equals("9.0.0"), project.reports("test").contains("demo.WordTest"));
        project.write(WORD, word("ward"));
        project.run(VERIFY);
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", List.of("demo.WordTest")), project.json(SELECTION).get("selectedTests"));
        assertTrue(project.passed());
    }

    /** Without the file nothing says which class ran what, so there is no receipt, and the message says what to do. */
    @Test
    void lostTestOwnersFailTheGateWithoutAReceipt() throws Exception {
        TestProject project = project("""
                test { useJUnitPlatform() }
                def owners = layout.buildDirectory.file('test-gate/executions/test.owners.json')
                def lost = providers.gradleProperty('lost').isPresent()
                tasks.named('testGateVerify') { doFirst { if (lost) { owners.get().asFile.delete() } } }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(VERIFY);
        assertTrue(project.passed());
        BuildResult lost = project.fail(VERIFY, "-Plost");
        assertTrue(lost.getOutput().contains("TEST_OWNERS: :test has no test owners ("), lost.getOutput());
        assertTrue(lost.getOutput().contains("The task writes them each time it runs for the gate or for a recording. "
                + "Run the build again."), lost.getOutput());
        assertFalse(lost.getOutput().contains("The receipt has the details"), lost.getOutput());
        assertFalse(project.exists("build/test-gate/receipt.json"));
        project.run(VERIFY);
        assertTrue(project.passed());
    }
}
