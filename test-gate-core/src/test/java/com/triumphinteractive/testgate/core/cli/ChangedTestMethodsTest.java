package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.EngineProject.UPPER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.io.File;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Changes to test declarations that preserve the remaining executions and pre-existing skips. */
class ChangedTestMethodsTest {

    @TempDir
    private Path temp;

    private RealRun realRun(Tasks tasks) throws Exception {
        return new RealRun(temp, tasks);
    }

    private void addSuiteEngines(RealRun run) {
        for (String library : System.getProperty("testgate.suiteEngines").split(File.pathSeparator)) {
            run.project.libraries.add(Path.of(library));
        }
    }

    @Test
    void renamingBaseAndSubclassTogetherStartsNewHistory() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String base = """
                package p;
                import org.junit.jupiter.api.Test;
                class OldBaseTest {
                    @Test void base() { new Upper().of("x"); }
                }
                """;
        String sub = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                class OldSubTest extends OldBaseTest {
                    @Test void sub() { new Upper().of("y"); }
                    @Test @Disabled void off() { }
                }
                """;
        run.write("src/test/java/p/OldBaseTest.java", base);
        run.write("src/test/java/p/OldSubTest.java", sub);
        run.record();

        run.delete("src/test/java/p/OldBaseTest.java");
        run.delete("src/test/java/p/OldSubTest.java");
        run.write("src/test/java/p/NewBaseTest.java", base.replace("OldBaseTest", "NewBaseTest"));
        run.write("src/test/java/p/NewSubTest.java",
                sub.replace("OldBaseTest", "NewBaseTest").replace("OldSubTest", "NewSubTest"));
        run.commitPlanAndRun();

        run.passes();

        run.write("src/test/java/p/NewSubTest.java", """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class NewSubTest extends NewBaseTest {
                    @Test @Tag("typo") void sub() { new Upper().of("y"); }
                }
                """);
        run.commitPlanAndRun();
        run.without(ran -> ran.runner().equals("p.NewSubTest") && ran.name().equals("sub()"));
        run.passes();
        assertTrue(run.project.output.contains("removed 'sub()' of p.OldSubTest"));
    }

    @Test
    void renamingAbstractBaseWithNestedAndSubclassTogetherKeepsTheExistingSkip() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String base = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class OldBase {
                    @Nested class Cases {
                        @Test void inherited() { new Upper().of("x"); }
                        @Test @Disabled void off() { }
                    }
                }
                """;
        run.write("src/test/java/p/OldBase.java", base);
        run.write("src/test/java/p/OldHeirTest.java", "package p;\nclass OldHeirTest extends OldBase { }\n");
        run.record();

        run.delete("src/test/java/p/OldBase.java");
        run.delete("src/test/java/p/OldHeirTest.java");
        run.write("src/test/java/p/NewBase.java", base.replace("OldBase", "NewBase"));
        run.write("src/test/java/p/NewHeirTest.java", "package p;\nclass NewHeirTest extends NewBase { }\n");
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void abstractClassWithStaticNestedSubclassAndExistingDisabledTest() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Test @Disabled void off() { }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                abstract class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Test @Disabled void off() { }
                    static class Fast extends UpperTest { }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void convertingTestToRepeatedTestWhenAnotherRepeatedTestExists() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.RepeatedTest;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @RepeatedTest(2) void first() { new Upper().of("x"); }
                    @Test void second() { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, source.replace("@Test void second()", "@RepeatedTest(2) void second()"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void movingClassByTagWhileDeletingParameterizedRow() throws Exception {
        RealRun run = realRun(Tasks.WITHOUT_SLOW);
        String source = """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void check(int v) { new Upper().of("x"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.write(RealRun.SLOW_TEST, RealRun.testClass("SlowTest", "slow", "own"));
        run.record();

        run.write(UPPER_TEST, source.replace("class UpperTest", "@org.junit.jupiter.api.Tag(\"slow\")\nclass UpperTest")
                .replace("{1, 2}", "{1}"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void makingClassAbstractWhileDeletingParameterizedTest() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void check(int v) { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.write(LOWER_TEST, "package p;\nclass LowerTest extends UpperTest { }\n");
        run.record();

        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                abstract class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void makingClassAbstractWhileConvertingTestToRepeatedTest() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                    @Test void repeatMe() { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.write(LOWER_TEST, "package p;\nclass LowerTest extends UpperTest { }\n");
        run.record();

        run.write(UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.RepeatedTest;
                import org.junit.jupiter.api.Test;
                abstract class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                    @RepeatedTest(2) void repeatMe() { new Upper().of("y"); }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void renamingParameterizedOrDisplayNameClassWithExistingSkip() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Test;
                class OldDisplayTest {
                    @Test @DisplayName("runs fine") void runs() { new Upper().of("x"); }
                    @Test @Disabled @DisplayName("known skip") void off() { }
                }
                """;
        run.write("src/test/java/p/OldDisplayTest.java", source);
        run.record();

        run.delete("src/test/java/p/OldDisplayTest.java");
        run.write("src/test/java/p/NewDisplayTest.java", source.replace("OldDisplayTest", "NewDisplayTest"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void reducingParameterizedClassValues() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedClass;
                import org.junit.jupiter.params.provider.ValueSource;
                @ParameterizedClass
                @ValueSource(ints = {1, 2})
                class UpperTest {
                    UpperTest(int value) { }
                    @Test void one() { new Upper().of("x"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, source.replace("{1, 2}", "{1}"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void deletingDisplayNameTestMatchingVoidHelper() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.DisplayName;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void keep() { new Upper().of("x"); }
                    @Test @DisplayName("reset") void resetsState() { reset(); }
                    void reset() { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, source.replace("    @Test @DisplayName(\"reset\") void resetsState() { reset(); }\n", ""));
        run.commitPlanAndRun();

        run.passes();

    }

    @Test
    void deletingJUnit4TestWhileMakingItsClassAbstract() throws Exception {
        RealRun run = realRun(Tasks.WITHOUT_SLOW);
        addSuiteEngines(run);
        String source = """
                package p;
                import org.junit.Test;
                public class VintageTest {
                    @Test public void one() { new Upper().of("x"); }
                    @Test public void two() { new Upper().of("y"); }
                }
                """;
        run.write("src/test/java/p/VintageTest.java", source);
        run.write(RealRun.SLOW_TEST, RealRun.testClass("SlowTest", "slow", "own"));
        run.record();

        run.write("src/test/java/p/VintageSubTest.java", "package p;\npublic class VintageSubTest extends VintageTest { }\n");
        run.record();
        run.write("src/test/java/p/VintageTest.java", """
                package p;
                import org.junit.Test;
                public abstract class VintageTest {
                    @Test public void one() { new Upper().of("x"); }
                }
                """);
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void renamingSuiteWithExistingDisabledMemberTest() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        addSuiteEngines(run);
        String suite = """
                package p;
                @org.junit.platform.suite.api.Suite
                @org.junit.platform.suite.api.SelectClasses({LowerTest.class})
                public class OldSuite { }
                """;
        run.write(LOWER_TEST, """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                public class LowerTest {
                    @Test public void a() { new Upper().of("x"); }
                    @Test @Disabled public void off() { }
                }
                """);
        run.write("src/test/java/p/OldSuite.java", suite);
        run.delete(UPPER_TEST);
        run.record();

        run.delete("src/test/java/p/OldSuite.java");
        run.write("src/test/java/p/NewSuite.java", suite.replace("OldSuite", "NewSuite"));
        run.commitPlanAndRun();

        run.passes();
    }

    @Test
    void renamingNestedClassWithExistingDisabledTest() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Nested class OldInner {
                        @Test void a() { new Upper().of("x"); }
                        @Test @Disabled void off() { }
                    }
                }
                """;
        run.write(UPPER_TEST, source);
        run.record();

        run.write(UPPER_TEST, source.replace("OldInner", "NewInner"));
        run.commitPlanAndRun();

        run.passes();
    }
}
