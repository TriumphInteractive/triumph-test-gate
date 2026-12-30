package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that the baseline ran and that no task runs after an edit, while every class still has a result somewhere. With
 * the published plugin, the real engine, and the real recorder.
 */
class RealEngineOwedTestsTest {

    private static final String VERIFY = "testGateVerify";
    private static final String MERGE = "testGateMergeCoverage";
    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String WORD_TEST = RealEngineResultsTest.WORD_TEST;
    private static final String TWO_TASKS = """
            test { useJUnitPlatform { excludeTags 'slow' } }
            tasks.register('slowTest', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                useJUnitPlatform { includeTags 'slow' }
            }
            testGate.testTasks = ['test', 'slowTest']
            """;

    @TempDir
    Path directory;

    /** One commit adds a task for slow tests, gives a test its tag, and disables it. */
    @Test
    void testThatMovesToANewTaskAndIsDisabledFailsTheGate() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        String test = """
                package demo;
                import org.junit.jupiter.api.*;
                class WordTest {
                    @Test void smoke() { Assertions.assertEquals("word", new Word().say()); }
                    %s @Test void handlesRefunds() { Assertions.assertEquals(4, new Word().say().length()); }
                }
                """;
        project.write(WORD_TEST, test.formatted(""));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        String script = project.read("build.gradle");
        assertTrue(script.contains("test { useJUnitPlatform() }"), script);
        project.write("build.gradle", script.replace("test { useJUnitPlatform() }\n", TWO_TASKS));
        project.write(WORD_TEST, test.formatted("@Tag(\"slow\") @Disabled"));
        BuildResult lost = project.fail(VERIFY);
        // Both tasks have a result of the class, and Gradle found nothing wrong.
        assertTrue(project.reports("test").contains("demo.WordTest"));
        assertEquals(Set.of("demo.WordTest"), project.reports("slowTest"));
        assertTrue(lost.getOutput().contains("NEW_SKIP: demo.WordTest skipped 'handlesRefunds()' 1 times in :slowTest, "
                + "and 0 times in the baseline."), lost.getOutput());
        assertFalse(project.passed());

        // The same change with a test that runs.
        project.write(WORD_TEST, test.formatted("@Tag(\"slow\")"));
        project.run(VERIFY);
        assertTrue(project.passed());
    }

    /** One commit makes a test class abstract. The only class that inherits its tests was disabled before. */
    @Test
    void testsThatOnlyADisabledClassInheritsFailTheGate() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        String storage = """
                package demo;
                import org.junit.jupiter.api.*;
                %s class WordTest {
                    @Test void roundTrip() { Assertions.assertEquals("word", new Word().say()); }
                    @Nested class Queries { @Test void filter() { Assertions.assertNotNull(new Word().say()); } }
                }
                """;
        String remote = "src/test/java/demo/RemoteTest.java";
        project.write(WORD_TEST, storage.formatted(""));
        project.write(remote, "package demo;\n@org.junit.jupiter.api.Disabled(\"no service\")\n"
                + "class RemoteTest extends WordTest { }\n");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);

        project.write(WORD_TEST, storage.formatted("abstract"));
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("TEST_NOT_EXECUTED: demo.WordTest ran 'roundTrip()' 1 times in :test in "
                + "the baseline."), lost.getOutput());
        assertFalse(project.passed());

        // The class that inherits the tests runs them now.
        project.write(remote, "package demo;\nclass RemoteTest extends WordTest { }\n");
        project.run(VERIFY);
        assertTrue(project.passed());
    }

    @Test
    void excludedSourceCannotDisappearFromAScopedOrCompleteRun() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test { useJUnitPlatform { excludeTags 'slow' } }
                if (project.hasProperty('fast')) sourceSets.test.java.exclude '**/WordTest.java'
                """);
        String test = """
                package demo;
                import org.junit.jupiter.api.*;
                class WordTest {
                    @Test void smoke() {}
                    @Test void refunds() { Assertions.assertEquals("word", new Word().say()); }
                }
                """;
        project.write(WORD_TEST, test);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("wrong"));
        BuildResult fast = project.fail(VERIFY, "-Pfast");
        assertEquals("FULL", project.json("build/test-gate/selection.json").get("decision"));
        assertTrue(fast.getOutput().contains("TEST_DISCOVERY_CHANGED"), fast.getOutput());
        assertTrue(fast.getOutput().contains("TEST_NOT_EXECUTED: demo.WordTest"), fast.getOutput());
        BuildResult normal = project.fail(VERIFY);
        assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
        assertTrue(normal.getOutput().contains("TEST_FAILED: demo.WordTest"), normal.getOutput());

        String renamed = test.replace("@Test void smoke", "@DisplayName(\"price sanity\") @Test void smoke");
        project.write(WORD_TEST, renamed.replace("@Test void refunds", "@Tag(\"slow\") @Test void refunds"));
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("FEWER_TESTS: demo.WordTest ran 'refunds()' 0"), lost.getOutput());
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("word"));
        project.write(WORD_TEST, renamed);
        project.run(VERIFY);

        project.write(WORD_TEST, test);
        project.append("build.gradle", "\nsourceSets.test.java.exclude '**/WordTest.java'\n");
        BuildResult excluded = project.fail(VERIFY);
        assertTrue(excluded.getOutput().contains("TEST_NOT_EXECUTED: demo.WordTest"), excluded.getOutput());
        assertTrue(excluded.getOutput().contains("TEST_DISCOVERY_CHANGED: :test no longer has the compiled class "
                + "demo.WordTest and no edit explains its removal. Check the test source sets and their exclusions."),
                excluded.getOutput());
        project.write(WORD_TEST, renamed);
        BuildResult edited = project.fail(VERIFY);
        assertTrue(edited.getOutput().contains("TEST_DISCOVERY_CHANGED"), edited.getOutput());
        assertTrue(edited.getOutput().contains("demo.WordTest"), edited.getOutput());
        assertTrue(project.read("build/test-gate/selection.json").contains(WORD_TEST + " still exists but produced no "
                + "class. Check the test source sets and their exclusions."), edited.getOutput());
        Files.delete(directory.resolve(WORD_TEST));
        BuildResult deleted = project.run(VERIFY);
        assertTrue(deleted.getOutput().contains("removed 'refunds()' of demo.WordTest"), deleted.getOutput());
    }

    /** The guide on missing tests shows this output. */
    @Test
    void aRowRemovedFromADataFileFailsWithAdvice() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        project.write(WORD_TEST, """
                package demo;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.CsvFileSource;
                class WordTest {
                    @ParameterizedTest @CsvFileSource(resources = "/prices.csv")
                    void price(String item, String price, String currency) { new Word().say(); }
                }
                """);
        String prices = "src/test/resources/prices.csv";
        project.write(prices, "tea,3,EUR\nmilk,1,EUR\nhoney,5,EUR\n");
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write(prices, "tea,3,EUR\nmilk,1,EUR\n");

        String output = project.fail(VERIFY).getOutput();
        assertTrue(output.contains("FULL: UNMAPPED_FILE: Nothing is known about what depends on " + prices + "."), output);
        assertEquals(List.of("FEWER_TESTS: demo.WordTest ran 'price(String, String, String)' 2 times in :test, and 3 "
                + "times in the baseline. No test source edit explains the drop. Check the input data and filters. If "
                + "you deliberately removed cases, review the change and record a new baseline."),
                output.lines().map(String::strip).filter(line -> line.startsWith("FEWER_TESTS")).distinct().toList());
    }

    @Test
    void equalInvocationLabelsCannotPayForAnotherMethodOrForTwoTasks() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        project.write(WORD_TEST, """
                package demo;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class WordTest {
                    @Tag("fast") @ParameterizedTest @ValueSource(ints = {1, 2})
                    void charge(int n) { new Word().say(); }
                    @Tag("slow") @ParameterizedTest @ValueSource(ints = {1, 2})
                    void refund(int n) { new Word().say(); }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        String original = project.read("build.gradle");
        project.write("build.gradle", original + TWO_TASKS);
        project.run(VERIFY);
        project.write("build.gradle", original + TWO_TASKS.replace("includeTags 'slow'", "includeTags 'fast'"));
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("FEWER_TESTS: demo.WordTest ran 'refund(int)' 0"), lost.getOutput());

        // Record a second baseline. Each task ran both methods. Removing a task loses one set of executions.
        project.write("build.gradle", original + TWO_TASKS.replace("includeTags 'slow'", "")
                .replace("excludeTags 'slow'", ""));
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write("build.gradle", original);
        BuildResult once = project.fail(VERIFY);
        assertTrue(once.getOutput().contains("'refund(int)' 2 times in the other tasks, and 4 times"), once.getOutput());
    }

    @Test
    void skipsAndShorterTablesOnThePlatformHaveMethodIdentities() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "id 'groovy'", """
                dependencies { testImplementation 'org.spockframework:spock-core:2.4-groovy-5.0' }
                test {
                    useJUnitPlatform()
                    systemProperty 'rows', project.findProperty('rows') ?: '3'
                }
                """);
        String java = """
                package demo;
                import java.util.stream.*;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.MethodSource;
                class WordTest {
                    @Test void smoke() { new Word().say(); }
                    @RepeatedTest(2) void again() {}
                    @ParameterizedTest(name = "same") @MethodSource("rows") void price(int n) {}
                    @TestFactory Stream<DynamicTest> deals() {
                        return rows().map(i -> DynamicTest.dynamicTest("discount", () -> Assertions.assertTrue(i > 0)));
                    }
                    static Stream<Integer> rows() { return IntStream.rangeClosed(1, Integer.getInteger("rows")).boxed(); }
                }
                """;
        String path = "src/test/groovy/demo/CashSpec.groovy";
        String spec = """
                package demo
                import spock.lang.*
                class CashSpec extends Specification {
                    @Shared int limit = 3
                    @Unroll("cash #amount")
                    def "correct amount"() {
                        expect: amount <= limit
                        where: amount << (1..Integer.getInteger('rows'))
                    }
                    def "order"() { expect: 1 + 1 == 2 }
                }
                """;
        project.write(WORD_TEST, java);
        project.write(path, spec);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY, "-PtestGateForceFull=true");
        BuildResult fewer = project.fail(VERIFY, "-PtestGateForceFull=true", "-Prows=2");
        for (String method : List.of("correct amount", "price(int)", "deals()")) {
            assertTrue(fewer.getOutput().contains("ran '" + method + "' 2 times"), fewer.getOutput());
        }
        project.write(WORD_TEST, java.replace("new Word().say()", "Assumptions.assumeTrue(false)"));
        project.write(path, spec.replace("def \"order\"", "@Ignore def \"order\"")
                .replace("@Unroll", "@Requires({ false }) @Unroll"));
        BuildResult skipped = project.fail(VERIFY);
        for (String method : List.of("correct amount", "order", "smoke()")) {
            assertTrue(skipped.getOutput().contains("skipped '" + method + "'"), skipped.getOutput());
        }
        project.write(WORD_TEST, java);
        project.write(path, spec.replace("    def \"order\"() { expect: 1 + 1 == 2 }\n", "    void order() {}\n"));
        BuildResult removed = project.run(VERIFY);
        assertTrue(removed.getOutput().contains("removed 'order' of demo.CashSpec"), removed.getOutput());
    }

    @Test
    void removingATaskCannotDiscardItsSourceSet() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform() }\n");
        String original = project.read("build.gradle");
        project.append("build.gradle", """
                testing.suites.register('integrationTest', JvmTestSuite) {
                    useJUnitJupiter('%s')
                    dependencies { implementation project() }
                }
                testGate.testTasks = ['test', 'integrationTest']
                """.formatted(System.getProperty("testgate.junit")));
        String source = "src/integrationTest/java/demo/WordTest.java";
        String test = """
                package demo;
                class WordTest {
                    @org.junit.jupiter.api.Test void one() { new Word().say(); }
                    @org.junit.jupiter.api.Test void two() { new Word().say(); }
                }
                """;
        project.write(source, test);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write("build.gradle", original);
        BuildResult lost = project.fail(VERIFY);
        assertTrue(lost.getOutput().contains("TEST_TASK_MISSING"), lost.getOutput());
        assertTrue(lost.getOutput().contains("FEWER_TESTS: demo.WordTest"), lost.getOutput());
        project.write(source, test.replace("one()", "edited()"));
        BuildResult edited = project.fail(VERIFY);
        assertTrue(edited.getOutput().contains("FEWER_TESTS: demo.WordTest"), edited.getOutput());
        project.append("build.gradle", "\ntestGate.policy.alwaysFullRun.enforceAppendOnlyTestEdits = false\n");
        BuildResult relaxed = project.fail(VERIFY);
        assertTrue(relaxed.getOutput().contains("FEWER_TESTS: demo.WordTest"), relaxed.getOutput());
        project.write("build.gradle", original);
        Files.delete(directory.resolve(source));
        project.write(WORD_TEST, test.replace("    @org.junit.jupiter.api.Test void two() { new Word().say(); }\n", ""));
        BuildResult moved = project.run(VERIFY);
        assertTrue(moved.getOutput().contains("removed 'two()' of demo.WordTest"), moved.getOutput());
        Files.delete(directory.resolve(WORD_TEST));
        project.run(VERIFY);
    }

    @Test
    void concreteParentCannotBorrowFromAnOverride() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", "test { useJUnitPlatform { excludeTags 'slow' } }\n");
        String parent = """
                package demo;
                import org.junit.jupiter.api.*;
                class WordTest {
                    @Test void one() { new Word().say(); }
                    @Nested class Details { @Test void inner() {} }
                }
                """;
        project.write(WORD_TEST, parent);
        project.write("src/test/java/demo/SubTest.java", """
                package demo;
                class SubTest extends WordTest {
                    @Override @org.junit.jupiter.api.Test void one() { new Word().say(); }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write(WORD_TEST, parent.replace("@Test void one()", "@Tag(\"slow\") @Test void one()"));
        BuildResult missing = project.fail(VERIFY);
        assertTrue(missing.getOutput().contains("FEWER_TESTS: demo.WordTest ran 'one()' 0"), missing.getOutput());
        project.write(WORD_TEST, parent.replace("class WordTest", "abstract class WordTest"));
        project.run(VERIFY);
    }

    @Test
    void moreRowsCannotReplaceFilteredMethodsWithInjectedParametersOrDisplayNames() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test { useJUnitPlatform { excludeTags 'slow' } }
                """);
        String source = """
                package demo;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class WordTest {
                    @Test void info(TestInfo info) { Assertions.assertNotNull(info); }
                    @Test @DisplayName("refund") void refund() { new Word().say(); }
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void amount(int n) {}
                }
                """;
        project.write(WORD_TEST, source);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        String added = source.replace("{1, 2}", "{1, 2, 3, 4}");
        project.write(WORD_TEST, added.replace("@Test ", "@Tag(\"slow\") @Test "));
        BuildResult missing = project.fail(VERIFY);
        for (String method : List.of("info(TestInfo)", "refund()")) {
            assertTrue(missing.getOutput().contains("ran '" + method + "' 0 times"), missing.getOutput());
        }
        project.write(WORD_TEST, added.replace("void refund()", "void refund(TestInfo info)"));
        BuildResult changed = project.run(VERIFY);
        assertTrue(changed.getOutput().contains("removed 'refund()' of demo.WordTest"), changed.getOutput());
    }

    @Test
    void aSkippedParameterizedClassCanStartRunningWithoutAnEdit() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test {
                    useJUnitPlatform()
                    systemProperty 'available', providers.gradleProperty('available').getOrElse('false')
                }
                """);
        project.write(WORD_TEST, """
                package demo;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
                import org.junit.jupiter.params.*;
                import org.junit.jupiter.params.provider.ValueSource;
                @EnabledIfSystemProperty(named = "available", matches = "true")
                @ParameterizedClass @ValueSource(ints = {1, 2})
                class WordTest {
                    @Parameter int n;
                    @Test void one() { new Word().say(); }
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.run(VERIFY, "-Pavailable=true", "-PtestGateForceFull=true");
        assertTrue(project.passed());
    }

    @Test
    void inheritedFixtureMethodCanBeDeletedFromItsDeclaringSource() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "id 'java-test-fixtures'", """
                dependencies {
                    testFixturesImplementation platform('org.junit:junit-bom:%s')
                    testFixturesImplementation 'org.junit.jupiter:junit-jupiter'
                }
                test { useJUnitPlatform() }
                """.formatted(System.getProperty("testgate.junit")));
        String path = "src/testFixtures/java/demo/WordContract.java";
        String contract = """
                package demo;
                public abstract class WordContract {
                    @org.junit.jupiter.api.Test public void again() { new Word().say(); }
                    @org.junit.jupiter.api.Disabled @org.junit.jupiter.api.Test public void later() {}
                }
                """;
        project.write(path, contract);
        project.write(WORD_TEST, """
                package demo;
                class WordTest extends WordContract {
                    @org.junit.jupiter.api.Test void own() {}
                }
                """);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write(path, contract.replace("@org.junit.jupiter.api.Test public void later()", "public void later()"));
        assertTrue(project.fail(VERIFY).getOutput().contains("FEWER_TESTS: demo.WordTest"));
        project.write(path, contract.replace(
                "@org.junit.jupiter.api.Disabled @org.junit.jupiter.api.Test public void later() {}", ""));
        project.run(VERIFY);
        project.write(path, contract.replace("@org.junit.jupiter.api.Test ", ""));
        assertTrue(project.fail(VERIFY).getOutput().contains("FEWER_TESTS: demo.WordTest"));
        project.write(path, "package demo; public abstract class WordContract {}\n");
        String removed = project.run(VERIFY).getOutput();
        assertTrue(removed.contains("removed 'again()' of demo.WordTest"), removed);
    }

    @Test
    void bareMethodsFieldsAndVintageRowsFollowTheirDeclarations() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                dependencies {
                    testImplementation 'junit:junit:4.13.2'
                    testRuntimeOnly 'org.junit.vintage:junit-vintage-engine'
                    testImplementation 'com.tngtech.archunit:archunit-junit5:1.4.1'
                    testImplementation 'net.jqwik:jqwik:1.9.3'
                }
                test { useJUnitPlatform() }
                """);
        project.append(".gitignore", ".jqwik-database\n");
        String checks = """
                package demo;
                import com.tngtech.archunit.junit.*;
                import com.tngtech.archunit.lang.ArchRule;
                import com.tngtech.archunit.core.domain.JavaClasses;
                import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
                @AnalyzeClasses(packages = "demo")
                class RulesTest {
                    @ArchTest static final ArchRule word = classes().that().haveSimpleName("Word").should().bePublic();
                    @ArchTest static final ArchRule other = word;
                    @ArchTest static void verify(JavaClasses classes) { word.check(classes); }
                }
                """;
        String props = """
                package demo;
                import net.jqwik.api.*;
                class WordProps {
                    @Example void other() {}
                    @Property boolean positive(@ForAll int n) { return true; }
                }
                """;
        String vintage = """
                package demo;
                import org.junit.Test;
                import org.junit.runners.Parameterized;
                @org.junit.runner.RunWith(Parameterized.class)
                public class WordTest {
                    @Parameterized.Parameters(name = "{0}") public static Object[] data() {
                        return new Object[]{"x", "y", "z"};
                    }
                    @Parameterized.Parameter public String s;
                    @Test public void legacy() { new Word().say(); }
                    @Test public void other() {}
                }
                """;
        String rules = "src/test/java/demo/RulesTest.java";
        String properties = "src/test/java/demo/WordProps.java";
        project.write(rules, checks);
        project.write(properties, props);
        project.write(WORD_TEST, vintage);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        project.write(rules, checks.replace("@ArchTest static final ArchRule other = word;", "")
                .replace("@ArchTest static void verify(JavaClasses classes) { word.check(classes); }", ""));
        project.write(properties, props.replace("@Property boolean positive(@ForAll int n) { return true; }", ""));
        project.write(WORD_TEST, vintage.replace("@Test public void other() {}", "").replace("\"z\"", "\"new\""));
        String removed = project.run(VERIFY).getOutput();
        for (String declaration : List.of("'other' of demo.RulesTest", "'verify' of demo.RulesTest",
                "'positive' of demo.WordProps", "'other' of demo.WordTest")) {
            assertTrue(removed.contains("removed " + declaration), removed);
        }
        project.write(WORD_TEST, vintage.replace(", \"z\"", ""));
        project.run(VERIFY);
        project.write(WORD_TEST, """
                package demo;
                class WordTest {
                    @org.junit.jupiter.api.Test void legacy() { new Word().say(); }
                    @org.junit.jupiter.api.Test void other() {}
                }
                """);
        project.run(VERIFY);
    }

    @Test
    void movingAPackageReportsTheRemovedTestsAndNewSkips() throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "", """
                test { useJUnitPlatform { excludeTags 'slow' } }
                """);
        String source = """
                package demo;
                import org.junit.jupiter.api.*;
                class WordTest {
                    @Test void one() {}
                    @Nested class Details { @Test void inner() {} }
                }
                class SpecialTest extends WordTest {
                    @Disabled @Test void later() {}
                }
                """;
        project.write(WORD_TEST, source);
        RealEngineClassPathTest.commit(directory);
        project.run(MERGE, COLLECT);
        Files.delete(directory.resolve(WORD_TEST));
        String moved = source.replace("package demo", "package other");
        for (String body : List.of(moved, moved.replace("@Test void inner()", "@Tag(\"slow\") @Test void inner()"))) {
            project.write("src/test/java/other/WordTest.java", body);
            BuildResult result = project.run(VERIFY);
            assertEquals("SCOPED", project.json("build/test-gate/selection.json").get("decision"));
            assertTrue(result.getOutput().contains("Note: WARNING: existing tests changed"), result.getOutput());
            assertTrue(result.getOutput().contains("removed 'inner()' of demo.WordTest$Details (run by demo.SpecialTest)"),
                    result.getOutput());
            assertTrue(result.getOutput().contains("other.SpecialTest skipped 'later()'"), result.getOutput());
        }
    }
}
