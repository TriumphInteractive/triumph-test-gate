package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Every kind of result that a test task can have, in the file of its test owners and in its reports, for the versions
 * of Gradle that the plugin supports: the first one, one in between, and that of this build. The rows are written down
 * here for the whole task. {@link TestLedger} compares them with the reports in both directions.
 */
class TestResultShapesTest {

    private static final Set<String> OTHERS = Set.of("demo.AlphaTest | works() 1/0/0", "demo.BetaTest | works() 1/0/0");

    @TempDir
    Path directory;

    private TestProject project(String version, String script) {
        // The first version does not run on Java 25.
        assumeTrue(Runtime.version().feature() < 25 || !version.equals("9.0.0"));
        TestProject project = TestProject.java(directory, script);
        return version.isEmpty() ? project : project.gradleVersion(version);
    }

    private static Set<String> with(Set<String> rows, String... more) {
        Set<String> result = new TreeSet<>(rows);
        result.addAll(List.of(more));
        assertEquals(rows.size() + more.length, result.size());
        return result;
    }

    /**
     * Two classes inherit the same factory, and one of them gives it up. Which one it is changes from run to run, and
     * no number in the reports does: only the file knows whose test it was.
     */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void aSkipThatMovesFromOneClassToAnotherIsSeen(String version) {
        TestProject project = project(version, """
                test { systemProperty 'skips', providers.gradleProperty('skips').get() }
                """);
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import java.util.List;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                abstract class Base {
                    @Nested class Cases {
                        @TestFactory List<DynamicTest> made() {
                            String testClass = Base.this.getClass().getSimpleName();
                            Assumptions.assumeFalse(testClass.equals(System.getProperty("skips")));
                            return List.of();
                        }
                        @Disabled @ParameterizedTest @ValueSource(ints = {1, 2}) void off(int value) { }
                    }
                }
                """);
        for (String name : List.of("EastTest", "WestTest")) {
            project.write("src/test/java/demo/" + name + ".java", "package demo;\nclass " + name
                    + " extends Base { @org.junit.jupiter.api.Test void own() { } }\n");
        }
        for (List<String> pair : List.of(List.of("EastTest", "WestTest"), List.of("WestTest", "EastTest"))) {
            String skips = "demo." + pair.get(0);
            String runs = "demo." + pair.get(1);
            for (String[] build : new String[][] {{"testGateVerify"},
                    {"testGateMergeCoverage", "-PtestGateCollect=true"}}) {
                List<String> arguments = new ArrayList<>(List.of(build));
                arguments.add("-Pskips=" + pair.get(0));
                // The stub engine takes a report with a skipped test for a red one.
                if (build.length == 1) {
                    project.fail(arguments.toArray(String[]::new));
                } else {
                    project.run(arguments.toArray(String[]::new));
                }
                assertEquals(with(OTHERS,
                        skips + " | own() 1/0/0",
                        skips + " > demo.Base$Cases | childless made() (made()) 0/1/0",
                        skips + " > demo.Base$Cases | childless off(int) (off(int)) 0/1/0",
                        runs + " | own() 1/0/0",
                        runs + " > demo.Base$Cases | childless made() (made()) 1/0/0",
                        runs + " > demo.Base$Cases | childless off(int) (off(int)) 0/1/0"),
                        TestLedger.rows(project, "", "test", version.equals("9.0.0")));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void everyResultOfJunitJupiterHasItsRow(String version) {
        TestProject project = project(version, "");
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
                import static org.junit.jupiter.api.DynamicTest.dynamicTest;
                import java.util.List;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.*;
                abstract class Base {
                    static Stream<String> none() { return Stream.of(); }
                    @Nested class Cases {
                        @ParameterizedTest @ValueSource(strings = {"x", "two  words", "<&>'", "x"})
                        void each(String value) { }
                        @TestFactory Stream<DynamicTest> made() {
                            return Stream.of(dynamicTest("dyn one", () -> { }), dynamicTest("dyn one", () -> { }),
                                    dynamicTest("dyn \\"two\\" \\\\", () -> { }));
                        }
                        @Test @DisplayName("shown \\u00e4\\u20ac \\ud83d\\ude00") void named() { }
                        @Test @DisplayName("lone\\ud83dx \\ufffe\\uffff") void unwritable() { }
                        @Test @Disabled void off() { }
                        @Test void aborted() { Assumptions.abort("no"); }
                        @RepeatedTest(value = 3, name = "again") void again(RepetitionInfo info) {
                            Assumptions.assumeTrue(info.getCurrentRepetition() != 2);
                            Assertions.assertTrue(info.getCurrentRepetition() != 3);
                        }
                        @Test void red() { Assertions.assertFalse(Base.this instanceof RedTest); }
                    }
                    @Nested class Childless {
                        @Disabled @DisplayName("shown template") @ParameterizedTest @ValueSource(ints = {1, 2})
                        void one(int value) { }
                        @Disabled @DisplayName("shown template") @ParameterizedTest @ValueSource(ints = {1, 2})
                        void two(int value) { }
                        @TestFactory List<DynamicTest> abortedFactory() { Assumptions.abort("no"); return null; }
                        @TestFactory List<DynamicTest> emptyFactory() { return List.of(); }
                        @TestFactory List<DynamicTest> failingFactory() { throw new IllegalStateException("factory"); }
                        @TestFactory List<DynamicNode> containers() {
                            return List.of(dynamicContainer("full", Stream.of(dynamicTest("inside", () -> { }))),
                                    dynamicContainer("hollow", Stream.of()));
                        }
                        @ParameterizedTest(allowZeroInvocations = true) @MethodSource("demo.Base#none")
                        void zero(String value) { }
                    }
                    @Nested @Disabled class Off {
                        @Test void never() { }
                        @RepeatedTest(2) void neverAgain() { }
                    }
                    @Nested class Broken {
                        @BeforeAll static void fails() { throw new IllegalStateException("before all"); }
                        @Test void unreachable() { }
                    }
                    @Nested class GivenUp {
                        @BeforeAll static void gives() { Assumptions.abort("before all"); }
                        @Test void unreachable() { }
                    }
                    @Nested class BrokenLate {
                        @AfterAll static void fails() { throw new IllegalStateException("after all"); }
                        @Test void reached() { }
                    }
                }
                """);
        for (String name : List.of("RedTest", "GreenTest")) {
            project.write("src/test/java/demo/" + name + ".java", "package demo;\nclass " + name
                    + " extends Base { @org.junit.jupiter.api.Test void own() { } }\n");
        }
        project.write("src/test/java/demo/Contract.java", """
                package demo;
                interface Contract { @org.junit.jupiter.api.Nested class Cases {
                    @org.junit.jupiter.api.Test void ofTheInterface() { } } }
                """);
        project.write("src/test/java/demo/ContractTest.java", """
                package demo;
                class ContractTest implements Contract { @org.junit.jupiter.api.Test void own() { } }
                """);
        project.write("src/test/java/demo/OffTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                @Disabled class OffTest { @Test void never() { } @Nested class In { @Test void neverInside() { } } }
                """);
        project.write("src/test/java/demo/GoneTest.java", """
                package demo;
                import org.junit.jupiter.api.*;
                class GoneTest { @Test @Tag("gone") void gone() { } }
                """);
        project.append("build.gradle", "test { useJUnitPlatform { excludeTags 'gone' } }\n");

        BuildResult result = project.fail("testGateVerify");

        assertEquals(SUCCESS, result.task(":test").getOutcome());
        assertTrue(result.getOutput().contains("failed: demo.Base"), result.getOutput());
        // GoneTest has no result: JUnit does not start a class without a test that the task may run.
        Set<String> expected = with(OTHERS,
                "demo.ContractTest | own() 1/0/0",
                // A member class of an interface is static, so JUnit runs it on its own and once.
                "demo.Contract$Cases | ofTheInterface() 1/0/0",
                "demo.OffTest | never() 0/1/0",
                "demo.OffTest > demo.OffTest$In | neverInside() 0/1/0");
        for (String testClass : List.of("demo.GreenTest", "demo.RedTest")) {
            String cases = testClass + " > demo.Base$Cases | ";
            String childless = testClass + " > demo.Base$Childless | ";
            expected = with(expected,
                    testClass + " | own() 1/0/0",
                    cases + "[1] \"x\" 1/0/0", cases + "[2] \"two  words\" 1/0/0",
                    cases + "[3] \"<&>'\" 1/0/0", cases + "[4] \"x\" 1/0/0",
                    cases + "dyn one 2/0/0", cases + "dyn \"two\" \\ 1/0/0",
                    cases + "shown \u00e4\u20ac \ud83d\ude00 1/0/0",
                    cases + "lone?x ?? 1/0/0",
                    cases + "off() 0/1/0",
                    cases + "aborted() 0/1/0",
                    cases + "again 2/1/1",
                    cases + "red() 1/0/" + (testClass.endsWith("RedTest") ? 1 : 0),
                    childless + "childless shown template (one(int)) 0/1/0",
                    childless + "childless shown template (two(int)) 0/1/0",
                    childless + "childless abortedFactory() (abortedFactory()) 0/1/0",
                    childless + "childless emptyFactory() (emptyFactory()) 1/0/0",
                    childless + "childless zero(String) (zero(String)) 1/0/0",
                    childless + "childless hollow (containers()[2]) 1/0/0",
                    childless + "inside 1/0/0",
                    childless + "initializationError 1/0/1",
                    testClass + " > demo.Base$Off | never() 0/1/0",
                    testClass + " > demo.Base$Off | childless neverAgain() (neverAgain()) 0/1/0",
                    testClass + " > demo.Base$Broken | initializationError 1/0/1",
                    testClass + " > demo.Base$GivenUp | unreachable() 0/1/0",
                    testClass + " > demo.Base$BrokenLate | reached() 1/0/0",
                    testClass + " > demo.Base$BrokenLate | executionError 1/0/1");
        }
        assertEquals(expected, TestLedger.rows(project, "", "test", version.equals("9.0.0")));
    }

    /** A parameterized class is the one class that can end without a child: disabled, or without an invocation. */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void aClassWithoutAnyTestHasARowOfItsOwn(String version) {
        TestProject project = project(version, "");
        project.write("src/test/java/demo/Classes.java", """
                package demo;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.*;
                import org.junit.jupiter.params.*;
                import org.junit.jupiter.params.provider.*;
                @Disabled @ParameterizedClass @ValueSource(ints = {1, 2})
                class DisabledTest { @Parameter int value; @Test void never() { } }
                @DisplayName("shown class") @ParameterizedClass(allowZeroInvocations = true) @MethodSource("none")
                class ZeroTest {
                    static Stream<String> none() { return Stream.of(); }
                    @Parameter String value;
                    @Test void never() { }
                }
                @ParameterizedClass @ValueSource(ints = {1, 2})
                class TwiceTest {
                    @Parameter int value;
                    @Test void each() { }
                    @Nested class In { @Test void inside() { } }
                }
                class OuterTest {
                    @Test void own() { }
                    @Nested @Disabled @ParameterizedClass @ValueSource(ints = {1, 2})
                    class Off { @Parameter int value; @Test void never() { } }
                }
                """);

        // Gradle does not say that these classes were disabled: it reports a success, or nothing.
        project.fail("testGateMergeCoverage", "-PtestGateCollect=true");
        project.run("testGateVerify");

        assertEquals(with(OTHERS,
                "demo.DisabledTest | childless DisabledTest (demo.DisabledTest) 1/0/0",
                "demo.ZeroTest | childless shown class (demo.ZeroTest) 1/0/0",
                "demo.TwiceTest | each() 2/0/0",
                "demo.TwiceTest > demo.TwiceTest$In | inside() 2/0/0",
                "demo.OuterTest | own() 1/0/0",
                "demo.OuterTest > demo.OuterTest$Off | childless Off (demo.OuterTest$Off) 1/0/0"),
                TestLedger.rows(project, "", "test", version.equals("9.0.0")));
    }

    /**
     * Suites of the JUnit Platform and of JUnit 4, whose members run on their own as well, a suite in a suite, other
     * runners of JUnit 4, and Spock, which reports an inherited feature under the specification that ran. The build
     * script has listeners of its own, and they hear what they hear without the gate.
     */
    @ParameterizedTest
    @ValueSource(strings = {"9.0.0", "9.4.1", ""})
    void suitesAndOtherTestEnginesHaveTheirRows(String version) {
        TestProject project = project(version, """
                dependencies {
                    testImplementation 'org.junit.platform:junit-platform-suite'
                    testImplementation 'junit:junit:4.13.2'
                    testRuntimeOnly 'org.junit.vintage:junit-vintage-engine'
                    testImplementation 'org.spockframework:spock-core:2.4-groovy-5.0'
                }
                class Heard implements TestListener {
                    void beforeSuite(TestDescriptor suite) { }
                    void afterSuite(TestDescriptor suite, TestResult result) { }
                    void beforeTest(TestDescriptor test) { }
                    void afterTest(TestDescriptor test, TestResult result) {
                        println "listener heard ${test.className} ${test.name} ${result.resultType}"
                    }
                }
                test {
                    addTestListener(new Heard())
                    afterTest { descriptor, result ->
                        println "closure heard ${descriptor.className} ${descriptor.name} ${result.resultType}"
                    }
                }
                """);
        project.write("build.gradle", project.read("build.gradle")
                .replaceFirst("plugins \\{", "plugins {\nid 'groovy'"));
        project.write("src/test/java/demo/Base.java", """
                package demo;
                import org.junit.jupiter.api.*;
                abstract class Base { @Nested class Cases { @Test void inherited() { } } }
                """);
        project.write("src/test/java/demo/MemberTest.java", """
                package demo;
                class MemberTest extends Base { @org.junit.jupiter.api.Test void own() { } }
                """);
        project.write("src/test/java/demo/PlatformSuite.java", """
                package demo;
                import org.junit.platform.suite.api.*;
                @Suite @SelectClasses(MemberTest.class) class PlatformSuite { }
                """);
        project.write("src/test/java/demo/OldBase.java", """
                package demo;
                public abstract class OldBase { @org.junit.Test public void old() { } }
                """);
        project.write("src/test/java/demo/OldTest.java", "package demo;\npublic class OldTest extends OldBase { }\n");
        for (String[] suite : new String[][] {{"OldSuite", "OldTest"}, {"OuterSuite", "OldSuite"}}) {
            project.write("src/test/java/demo/" + suite[0] + ".java", """
                    package demo;
                    import org.junit.runner.RunWith;
                    import org.junit.runners.Suite;
                    @RunWith(Suite.class) @Suite.SuiteClasses(%s.class) public class %s { }
                    """.formatted(suite[1], suite[0]));
        }
        project.write("src/test/java/demo/EnclosedTest.java", """
                package demo;
                @org.junit.runner.RunWith(org.junit.experimental.runners.Enclosed.class)
                public class EnclosedTest { public static class In { @org.junit.Test public void inside() { } } }
                """);
        project.write("src/test/java/demo/ValuesTest.java", """
                package demo;
                import org.junit.runners.Parameterized;
                @org.junit.runner.RunWith(Parameterized.class)
                public class ValuesTest {
                    @Parameterized.Parameters public static Object[] values() { return new Object[] {1, 2}; }
                    public ValuesTest(int value) { }
                    @org.junit.Test public void each() { }
                }
                """);
        project.write("src/test/groovy/demo/BaseSpec.groovy", """
                package demo
                abstract class BaseSpec extends spock.lang.Specification {
                    def "shared #value"() {
                        expect: value > 0
                        where: value << [1, 2]
                    }
                }
                """);
        project.write("src/test/groovy/demo/OneSpec.groovy", """
                package demo
                class OneSpec extends BaseSpec {
                    def "own feature"() { expect: true }
                }
                """);
        project.write("src/test/groovy/demo/TwoSpec.groovy", "package demo\nclass TwoSpec extends BaseSpec { }\n");

        // The closures are deprecated since the last of these versions, and the script is allowed to use them.
        BuildResult result = project.runner("testGateVerify").build();
        result = project.runner("testGateVerify").build();
        assertTrue(result.getOutput().contains("Reusing configuration cache."), result.getOutput());

        assertEquals(with(OTHERS,
                "demo.MemberTest | own() 1/0/0",
                "demo.MemberTest > demo.Base$Cases | inherited() 1/0/0",
                "demo.PlatformSuite > demo.MemberTest | own() 1/0/0",
                "demo.PlatformSuite > demo.MemberTest > demo.Base$Cases | inherited() 1/0/0",
                "demo.OldTest | old 1/0/0",
                "demo.OldSuite > demo.OldTest | old 1/0/0",
                "demo.OuterSuite > demo.OldSuite > demo.OldTest | old 1/0/0",
                "demo.EnclosedTest > demo.EnclosedTest$In | inside 1/0/0",
                "demo.ValuesTest | each[0] 1/0/0", "demo.ValuesTest | each[1] 1/0/0",
                "demo.OneSpec | shared 1 1/0/0", "demo.OneSpec | shared 2 1/0/0", "demo.OneSpec | own feature 1/0/0",
                "demo.TwoSpec | shared 1 1/0/0", "demo.TwoSpec | shared 2 1/0/0"),
                TestLedger.rows(project, "", "test", version.equals("9.0.0")));
        for (String heard : List.of("listener heard", "closure heard")) {
            assertEquals(2, count(result, heard + " demo.Base$Cases inherited() SUCCESS"), result.getOutput());
            assertEquals(3, count(result, heard + " demo.OldTest old SUCCESS"), result.getOutput());
        }
        assertFalse(result.getOutput().contains("FAILURE"), result.getOutput());
    }

    private static long count(BuildResult result, String line) {
        return result.getOutput().lines().filter(line::equals).count();
    }
}
