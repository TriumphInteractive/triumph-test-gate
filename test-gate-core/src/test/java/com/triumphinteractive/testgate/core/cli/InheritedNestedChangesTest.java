package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.RealRun.BASE;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.SLOW_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.base;
import static com.triumphinteractive.testgate.core.cli.RealRun.heir;
import static com.triumphinteractive.testgate.core.cli.RealRun.ran;
import static com.triumphinteractive.testgate.core.cli.RealRun.testClass;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Changes of test classes that inherit a {@code @Nested} class, and the same changes of classes that declare their
 * tests: the test owners say which class ran a result, so both follow the same rules.
 */
class InheritedNestedChangesTest {

    private static final String NESTED = "p.Base$Cases";
    private static final String UPPER_TEST = EngineProject.UPPER_TEST;
    private static final String NEW_TEST = "src/test/java/p/NewTest.java";

    @TempDir
    private Path temp;
    private RealRun run;

    private void start(Tasks tasks) throws Exception {
        run = new RealRun(temp, tasks);
    }

    private void assertDecision(String decision, Map<String, Object> plan) {
        assertEquals(decision, plan.get("decision"), run.project.output);
    }

    @Test
    void newClassHasToRunTheNestedClass() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "a", "b"));
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.record();
        run.write(NEW_TEST, heir("NewTest", null, ""));
        assertDecision("SCOPED", run.commitPlanAndRun());
        assertEquals(List.of("a() by p.NewTest", "a() by p.UpperTest", "b() by p.NewTest", "b() by p.UpperTest"),
                ran(run.first, NESTED));
        run.passes();

        run.withoutRunOf("p.NewTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.NewTest was selected for :test but did not run.");
    }

    /** After a typing error in its tag no task runs SlowTest. */
    @Test
    void classThatNoTaskRunsAfterAnEditOfItsTagFails() throws Exception {
        start(Tasks.FAST_AND_SLOW);
        run.write(BASE, base("", "a", "b"));
        run.write(UPPER_TEST, heir("UpperTest", "fast", "own"));
        run.write(SLOW_TEST, heir("SlowTest", "slow", ""));
        run.write("src/test/java/p/OtherSlowTest.java", testClass("OtherSlowTest", "slow", "own"));
        run.record();
        assertEquals(List.of("a() by p.UpperTest", "b() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(List.of("a() by p.SlowTest", "b() by p.SlowTest"), ran(run.second, NESTED));

        run.write(SLOW_TEST, heir("SlowTest", "slwo", ""));
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(run.commitPlanAndRun()), run.project.output);
        assertEquals(List.of("a() by p.UpperTest", "b() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(List.of(), ran(run.second, NESTED));
        // The proof that the first task leaves the class out was one for the tag that it had.
        run.fails("TEST_NOT_EXECUTED: p.SlowTest was selected for :integrationTest but did not run.",
                "TEST_NOT_EXECUTED: p.SlowTest was selected for :test but did not run.");
    }

    /** Both classes run in both tasks. After a typing error in one of its two tags, UpperTest runs in one task. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classOfTwoTasksThatLosesOneByAnEditOfItsTagFails(boolean inherited) throws Exception {
        start(Tasks.FAST_AND_SLOW);
        run.write(BASE, base("", "inherited"));
        String upper = "@org.junit.jupiter.api.Tag(\"fast\")\n" + (inherited ? heir("UpperTest", "slow", "")
                : testClass("UpperTest", "slow", "own")).substring("package p;\n".length());
        run.write(UPPER_TEST, "package p;\n" + upper);
        run.write(LOWER_TEST, "package p;\n" + upper.replace("UpperTest", "LowerTest"));
        run.record();
        String reported = inherited ? NESTED : "p.UpperTest";
        String test = inherited ? "inherited()" : "own()";
        assertEquals(1, ran(run.first, reported).stream().filter((test + " by p.UpperTest")::equals).count());
        assertEquals(1, ran(run.second, reported).stream().filter((test + " by p.UpperTest")::equals).count());

        run.write(UPPER_TEST, "package p;\n" + upper.replace("\"slow\"", "\"slwo\""));
        run.commitPlanAndRun();
        assertEquals(List.of(), run.second.stream().filter(ran -> ran.runner().equals("p.UpperTest")).toList());
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :integrationTest but did not run. The plan names an "
                + "edit of its sources, which explains a class whose tests run in another test task now. But "
                + reported + (inherited ? " (run by p.UpperTest)" : "") + " ran '" + test
                + "' 1 times in the other tasks, and 2 times in the baseline.");
    }

    @Test
    void classThatMovesToTheSourceSetOfAnotherTaskHasToRunTheNestedClassThere() throws Exception {
        start(Tasks.SOURCE_SETS);
        run.write("src/main/java/p/Base.java", base("public ", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(EngineProject.SECOND_SOURCES + "/p/SlowTest.java", heir("SlowTest", null, "own"));
        run.record();
        assertEquals(List.of("inherited() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(List.of("inherited() by p.SlowTest"), ran(run.second, NESTED));

        run.project.repo.git("mv", UPPER_TEST, EngineProject.SECOND_SOURCES + "/p/UpperTest.java");
        run.commitPlanAndRun();
        assertEquals(List.of("inherited() by p.SlowTest", "inherited() by p.UpperTest"), ran(run.second, NESTED));
        run.passes();

        run.withoutRunOf("p.UpperTest", NESTED);
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.UpperTest) ran 'inherited()' 0 times in the other tasks, and 1 "
                + "times in the baseline of :test, which does not have the class any more.",
                "FEWER_TESTS: p.UpperTest ran 1 tests in the other tasks, and 2 in the baseline of :test");
    }

    /**
     * The other task runs only the tag "slow". The nested class or one test of the moved class has it, the other
     * tests do not, so they run nowhere any more.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classThatMovesToATaskThatLeavesItsOtherTestsOutFails(boolean inherited) throws Exception {
        start(Tasks.SLOW_SOURCE_SET);
        String slow = "@org.junit.jupiter.api.Tag(\"slow\") ";
        run.write("src/main/java/p/Base.java", base("public ", "inherited").replace("@Nested", slow + "@Nested"));
        run.write(UPPER_TEST, inherited ? heir("UpperTest", null, "own")
                : testClass("UpperTest", null, RealRun.test("own") + "    " + slow + RealRun.test("tagged").strip()
                        + "\n"));
        run.write(EngineProject.SECOND_SOURCES + "/p/SlowTest.java", heir("SlowTest", null, ""));
        run.record();
        assertEquals(2, run.first.stream().filter(ran -> ran.runner().equals("p.UpperTest")).count());

        run.project.repo.git("mv", UPPER_TEST, EngineProject.SECOND_SOURCES + "/p/UpperTest.java");
        run.commitPlanAndRun();
        assertEquals(1, run.second.stream().filter(ran -> ran.runner().equals("p.UpperTest")).count());
        run.fails("FEWER_TESTS: p.UpperTest ran 'own()' 0 times in the other tasks, and 1 times in the "
                + "baseline of :test",
                "FEWER_TESTS: p.UpperTest ran 1 tests in the other tasks, and 2 in the baseline of :test");
    }

    @Test
    void classThatGetsTheTagOfAnotherTaskHasToRunTheNestedClassThere() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(LOWER_TEST, heir("LowerTest", null, "own"));
        run.write(SLOW_TEST, heir("SlowTest", "slow", "own"));
        run.record();
        assertEquals(List.of("inherited() by p.LowerTest", "inherited() by p.UpperTest"), ran(run.first, NESTED));

        run.write(UPPER_TEST, heir("UpperTest", "slow", "own"));
        run.commitPlanAndRun();
        assertEquals(List.of("inherited() by p.LowerTest"), ran(run.first, NESTED));
        assertEquals(List.of("inherited() by p.SlowTest", "inherited() by p.UpperTest"), ran(run.second, NESTED));
        run.passes();

        run.withoutRunOf("p.UpperTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run. The plan names an edit of "
                + "its sources, which explains a class whose tests run in another test task now. But p.Base$Cases (run "
                + "by p.UpperTest) ran 'inherited()' 0 times in the other tasks, and 1 times in the baseline.");
    }

    /** One class is deleted and another one gets the tag of the other task, in one commit. */
    @Test
    void twoChangesAtOnceAreComparedForEachClass() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.write(SLOW_TEST, heir("SlowTest", "slow", ""));
        run.record();

        run.delete(LOWER_TEST);
        run.write(UPPER_TEST, heir("UpperTest", "slow", ""));
        run.commitPlanAndRun();
        assertEquals(List.of("inherited() by p.SlowTest", "inherited() by p.UpperTest"), ran(run.second, NESTED));
        run.passes();

        run.withoutRunOf("p.UpperTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.",
                "TEST_NOT_EXECUTED: p.UpperTest was selected for :integrationTest but did not run.");
    }

    @Test
    void newTestInAClassOfOneTaskLeavesTheClassOfTheOtherTaskAlone() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(SLOW_TEST, heir("SlowTest", "slow", "own"));
        run.record();

        run.write(SLOW_TEST, heir("SlowTest", "slow", RealRun.test("own") + RealRun.test("extra")));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertDecision("SCOPED", plan);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest"), ":test", List.of("p.SlowTest", "p.UpperTest")),
                plan.get("selectedTests"));
        assertEquals(List.of("inherited() by p.SlowTest"), ran(run.second, NESTED));
        run.passes();

        run.withoutRunOf("p.SlowTest", NESTED);
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.SlowTest) ran 'inherited()' 0 times in :integrationTest, and 1 "
                + "times in the baseline.");
    }

    /** The skip of a class that gets the tag of the other task moves with it, and is no new one. */
    @Test
    void skipOfAClassThatGetsTheTagOfAnotherTaskMovesWithIt() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        String members = RealRun.test("one") + "    @org.junit.jupiter.api.Disabled\n" + RealRun.test("off");
        run.write(UPPER_TEST, testClass("UpperTest", null, members));
        run.write(SLOW_TEST, testClass("SlowTest", "slow", "own"));
        run.record();

        run.write(UPPER_TEST, testClass("UpperTest", "slow", members));
        run.commitPlanAndRun();
        assertEquals(List.of("?off() by p.UpperTest", "one() by p.UpperTest"), ran(run.second, "p.UpperTest"));
        run.passes();

        // The move must not bring a new skip.
        run.write(UPPER_TEST, testClass("UpperTest", "slow", "    @org.junit.jupiter.api.Disabled\n" + members
                + RealRun.test("two")));
        run.commitPlanAndRun();
        run.fails("NEW_SKIP: p.UpperTest skipped 'one()' 1 times in :integrationTest, and 0 times in the baseline.",
                "TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.");
    }

    private static final String CONDITIONAL_BASE = """
            package p;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.condition.EnabledIf;
            abstract class Base {
                boolean extra() { return false; }
                @Nested class Cases {
                    boolean extra() { return Base.this.extra(); }
                    @Test void inherited() { new Upper().of("x"); }
                    @Test @EnabledIf("extra") void conditional() { new Upper().of("y"); }
                }
            }
            """;
    private static final String WITH_EXTRA = "    boolean extra() { return true; }\n";

    /** The skip of a class that is gone does not stand in for a new skip of a class that is left. */
    @Test
    void deletedClassThatSkippedATestDoesNotHideANewSkipOfAnotherClass() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, CONDITIONAL_BASE);
        run.write(UPPER_TEST, heir("UpperTest", null, WITH_EXTRA));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.write("src/test/java/p/ThirdTest.java", heir("ThirdTest", null, ""));
        run.record();
        assertEquals(List.of("?conditional() by p.LowerTest", "?conditional() by p.ThirdTest",
                "conditional() by p.UpperTest", "inherited() by p.LowerTest", "inherited() by p.ThirdTest",
                "inherited() by p.UpperTest"), ran(run.first, NESTED));

        run.delete("src/test/java/p/ThirdTest.java");
        run.commitPlanAndRun();
        run.passes();

        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.commitPlanAndRun();
        assertEquals(List.of("?conditional() by p.LowerTest", "?conditional() by p.UpperTest",
                "inherited() by p.LowerTest", "inherited() by p.UpperTest"), ran(run.first, NESTED));
        run.fails("NEW_SKIP: p.Base$Cases (run by p.UpperTest) skipped 'conditional()' 1 times in :test, and 0 times "
                + "in the baseline.");
    }

    /** Two of three classes run the conditional test. One of them is deleted, and the others do what they did. */
    @Test
    void deletedClassThatRanWhatAnotherClassSkipsTakesItsRunAlong() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, CONDITIONAL_BASE);
        run.write(UPPER_TEST, heir("UpperTest", null, WITH_EXTRA));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.write("src/test/java/p/FourthTest.java", heir("FourthTest", null, WITH_EXTRA));
        run.record();

        run.delete(UPPER_TEST);
        run.commitPlanAndRun();
        assertEquals(List.of("?conditional() by p.LowerTest", "conditional() by p.FourthTest",
                "inherited() by p.FourthTest", "inherited() by p.LowerTest"), ran(run.first, NESTED));
        run.passes();
    }

    /** A parameterized nested test with five values for one class and one for the other, which stays. */
    @Test
    void deletedClassWithMoreInvocationsThanTheOtherTakesThemAlong() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ArgumentsSource;
                abstract class Base {
                    @Nested class Cases {
                        @ParameterizedTest @ArgumentsSource(Values.class) void each(String value) {
                            new Upper().of(value);
                        }
                    }
                }
                """);
        run.write("src/test/java/p/Values.java", """
                package p;
                import java.util.stream.Stream;
                import org.junit.jupiter.api.extension.ExtensionContext;
                import org.junit.jupiter.params.provider.Arguments;
                import org.junit.jupiter.params.provider.ArgumentsProvider;
                import org.junit.jupiter.params.support.ParameterDeclarations;
                class Values implements ArgumentsProvider {
                    public Stream<Arguments> provideArguments(ParameterDeclarations all, ExtensionContext context) {
                        return Stream.of("a", "b", "c", "d", "e").map(Arguments::of)
                                .limit(context.getUniqueId().contains("LowerTest") ? 5 : 1);
                    }
                }
                """);
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();
        assertEquals(6, ran(run.first, NESTED).size());

        run.delete(LOWER_TEST);
        run.commitPlanAndRun();
        assertEquals(1, ran(run.first, NESTED).size());
        run.passes();
        run.withoutRunOf("p.UpperTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.");
    }

    @Test
    void renamedClassHasToRunTheNestedClass() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();

        run.delete(LOWER_TEST);
        run.write("src/test/java/p/RenamedTest.java", heir("RenamedTest", null, ""));
        run.commitPlanAndRun();
        assertEquals(List.of("inherited() by p.RenamedTest", "inherited() by p.UpperTest"), ran(run.first, NESTED));
        run.passes();

        run.withoutRunOf("p.RenamedTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.RenamedTest was selected for :test but did not run.");
    }

    /** Each task runs what the other one leaves out, by tags of methods: SlowTest never runs the nested class. */
    @Test
    void classThatNeverRanTheNestedClassOwesNoRunOfIt() throws Exception {
        start(Tasks.FAST_AND_SLOW);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", "fast", ""));
        run.write(SLOW_TEST, heir("SlowTest", null, "    @org.junit.jupiter.api.Tag(\"slow\")\n"
                + RealRun.test("own")));
        run.record();
        assertEquals(List.of("inherited() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(List.of(), ran(run.second, NESTED));

        run.editUpper();
        assertDecision("SCOPED", run.commitPlanAndRun());
        assertEquals(List.of("own() by p.SlowTest"), ran(run.second, "p.SlowTest"));
        run.passes();
    }

    /** UpperTest runs the nested class in one task and a test of its own in each. An edit does not change that. */
    @Test
    void editedClassWithTestsInTwoTasksOwesTheNestedClassOnlyWhereItRan() throws Exception {
        start(Tasks.FAST_AND_SLOW);
        String fast = "    @org.junit.jupiter.api.Tag(\"fast\")\n";
        String slow = "    @org.junit.jupiter.api.Tag(\"slow\")\n";
        run.write(BASE, base("", "inherited").replace("    @Nested", fast + "    @Nested"));
        String upper = heir("UpperTest", null, fast + RealRun.test("fastOwn") + slow + RealRun.test("slowOwn"));
        run.write(UPPER_TEST, upper);
        run.write(LOWER_TEST, heir("LowerTest", null, fast + RealRun.test("fastOwn")));
        run.record();
        assertEquals(List.of("inherited() by p.LowerTest", "inherited() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(List.of(), ran(run.second, NESTED));

        run.write(UPPER_TEST, upper.replaceFirst("\"x\"", "\"changed\""));
        assertDecision("FULL", run.commitPlanAndRun());
        run.passes();
    }

    /** A second task with the same classes and no filter. What a class skips in the first task is no new skip there. */
    @Test
    void newTaskMaySkipWhatTheOldTaskSkips() throws Exception {
        start(Tasks.ONE);
        String off = "    @org.junit.jupiter.api.Disabled\n" + RealRun.test("off");
        run.write(BASE, base("", "inherited").replace("class Cases {\n", "class Cases {\n" + off));
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, off + RealRun.test("own")));
        run.record();
        assertEquals(List.of("?off() by p.LowerTest", "?off() by p.UpperTest", "inherited() by p.LowerTest",
                "inherited() by p.UpperTest"), ran(run.first, NESTED));

        run.project.secondTask = ":integrationTest";
        run.project.splitByTag = true;
        run.commitPlanAndRun();
        run.second = run.first;
        run.writeResults();
        run.passes();
    }

    /** A complete run after an edit of production code: each class owes each nested class that it ran, at any depth. */
    @Test
    void eachClassOwesEachNestedClassThatItRan() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                abstract class Base {
                    @Nested class Outer {
                        @Test void outer() { new Upper().of("x"); }
                        @Nested class Inner {
                            @Test void inner() { new Upper().of("y"); }
                        }
                    }
                    @Nested class Other {
                        @Test void other() { new Upper().of("z"); }
                    }
                }
                """);
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();
        run.editUpper();
        assertDecision("SCOPED", run.commitPlanAndRun());
        run.passes();
        var all = run.first;
        for (String nested : List.of("Outer$Inner inner()", "Outer outer()", "Other other()")) {
            String reported = "p.Base$" + nested.substring(0, nested.indexOf(' '));
            run.first = all;
            run.withoutRunOf("p.LowerTest", reported);
            run.fails("FEWER_TESTS: " + reported + " (run by p.LowerTest) ran '"
                    + nested.substring(nested.indexOf(' ') + 1) + "' 0 times in :test, and 1 times in the baseline.",
                    "FEWER_TESTS: p.LowerTest ran 2 tests in :test, and 3 in the baseline.");
        }
    }

    /** The project has no class file of the base class: only the test owners know that its nested class ran twice. */
    @Test
    void baseClassOfALibraryIsNoDifference() throws Exception {
        start(Tasks.ONE);
        run.project.library("shared-tests", "lib/SharedBase.java", """
                package lib;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                public abstract class SharedBase {
                    @Nested public class Cases {
                        @Test void inherited() { }
                    }
                }
                """);
        run.write(UPPER_TEST, "package p;\nclass UpperTest extends lib.SharedBase {\n}\n");
        run.write(LOWER_TEST, "package p;\nclass LowerTest extends lib.SharedBase {\n}\n");
        run.record();
        assertEquals(List.of("inherited() by p.LowerTest", "inherited() by p.UpperTest"),
                ran(run.first, "lib.SharedBase$Cases"));
        run.editUpper();
        run.commitPlanAndRun();
        run.passes();
        run.withoutRunOf("p.UpperTest", "lib.SharedBase$Cases");
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.");
    }

    /**
     * An edit of a base class explains a missing test of each class below it if it removed that test, and not if the
     * base class still has it. It explains no class without any result. That holds for a test of the nested class and
     * for one that the base class declares alike.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void namedEditOfTheBaseClassExplainsOnlyTheTestThatItRemoved(boolean nested) throws Exception {
        start(Tasks.ONE);
        String source = nested ? base("", "first", "second") : "package p;\nabstract class Base {\n"
                + RealRun.test("first") + RealRun.test("second") + "}\n";
        run.write(BASE, source);
        run.write(UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();

        run.write(BASE, source.replaceFirst("\"x\"", "\"y\""));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(plan), run.project.output);
        run.passes();
        var all = run.first;
        run.without(ran -> ran.runner().equals("p.UpperTest") && ran.name().equals("first()"));
        run.fails("FEWER_TESTS: " + (nested ? NESTED + " (run by p.UpperTest)" : "p.UpperTest") + " ran 'first()' 0 "
                + "times in :test, and 1 times in the baseline. The method is still there");
        run.first = all;
        run.without(ran -> ran.runner().equals("p.LowerTest"));
        run.fails("TEST_NOT_EXECUTED: p.LowerTest was selected for :test but did not run.");

        run.write(BASE, source.replaceFirst(" *@Test void first.*\n| *@org.junit.jupiter.api.Test void first.*\n", ""));
        run.commitPlanAndRun();
        assertEquals(List.of(), run.first.stream().filter(ran -> ran.name().equals("first()")).toList());
        run.passes();
    }

    /** Probe B: the child inherits what the base class ran itself, and its own run of that is all that is left. */
    @Test
    void baseClassMadeAbstractLeavesItsTestsToTheSubclass() throws Exception {
        start(Tasks.ONE);
        String file = "src/test/java/p/ConcreteBaseTest.java";
        String source = base("", "inherited").replace("abstract class Base {\n",
                "class ConcreteBaseTest {\n" + RealRun.test("own"));
        run.write(file, source);
        run.write("src/test/java/p/ChildTest.java", "package p;\nclass ChildTest extends ConcreteBaseTest { }\n");
        run.record();
        run.write(file, source.replace("class ConcreteBaseTest", "abstract class ConcreteBaseTest"));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertDecision("FULL", plan);
        assertEquals(Map.of(":test", List.of("p.AdderTest", "p.ChildTest", "p.UpperTest")), plan.get("selectedTests"));
        run.passes();
        run.without(ran -> ran.runner().equals("p.ChildTest"));
        run.fails("TEST_NOT_EXECUTED: p.ChildTest was selected for :test but did not run.",
                "TEST_NOT_EXECUTED: p.ConcreteBaseTest ran 'own()' 1 times in :test in the baseline.");
    }

    /** Probe A: a bridge or a type argument changes nothing about the class that runs the nested class. */
    @Test
    void genericBaseClassCountsForEachSubclass() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "inherited").replace("class Base", "class Base<T>")
                .replace("    @Nested", "    abstract T value();\n    @Nested"));
        run.write(UPPER_TEST, heir("UpperTest", null, "    String value() { return \"x\"; }\n")
                .replace("extends Base", "extends Base<String>"));
        run.write(LOWER_TEST, heir("LowerTest", null, "    Integer value() { return 1; }\n")
                .replace("extends Base", "extends Base<Integer>"));
        run.record();
        run.editUpper();
        assertDecision("SCOPED", run.commitPlanAndRun());
        run.passes();
        run.withoutRunOf("p.LowerTest", NESTED);
        run.fails("TEST_NOT_EXECUTED: p.LowerTest was selected for :test but did not run.");
    }

    /** ADV 4: the baseline has nothing of a new task, so nothing says which classes it has to run. */
    @Test
    void newTaskOwesNothingThatOnlyTheOldTaskRan() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "inherited"));
        run.write(UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();
        run.project.secondTask = ":integrationTest";
        run.project.splitByTag = true;
        run.project.graph();
        assertDecision("FULL", run.project.plan());
        run.writeResults();
        run.project.reportSecond("AdderTest", "one()");
        run.passes();
        run.project.reportSecond("AdderTest", "!one()");
        run.fails("TEST_FAILED: p.AdderTest failed in :integrationTest.");
    }

    /** ADV 7c: the annotation of JUnit 4, which Jupiter does not run. The graph does not know which engines there are. */
    @Test
    void testThatNoEngineRunsAfterAWrongImportFails() throws Exception {
        start(Tasks.ONE);
        run.project.library("junit4", "org/junit/Test.java", "package org.junit;\nimport java.lang.annotation.*;\n"
                + "@Retention(RetentionPolicy.RUNTIME)\npublic @interface Test { }\n");
        run.record();
        run.write(UPPER_TEST, "package p;\nclass UpperTest {\n    @org.junit.Test public void one() { }\n}\n");
        assertDecision("FULL", run.commitPlanAndRun());
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.");
    }

    /**
     * A skipped test that the baseline does not know takes nothing away, unless a test of the baseline is missing:
     * then it may be that one with another name.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void skippedTestThatReplacesARemovedOneIsANewSkip(boolean inherited) throws Exception {
        start(Tasks.ONE);
        String off = "    @org.junit.jupiter.api.Disabled @org.junit.jupiter.api.Test void later() { }\n";
        String before = base("", "inherited", "removed");
        if (inherited) {
            run.write(BASE, before);
            run.write(UPPER_TEST, heir("UpperTest", null, "own"));
            run.write(LOWER_TEST, heir("LowerTest", null, "own"));
        } else {
            run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("own") + RealRun.test("removed")));
        }
        run.record();
        if (inherited) {
            run.write(BASE, base("", "inherited").replace("class Cases {\n", "class Cases {\n" + off));
        } else {
            run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("own") + off));
        }
        assertDecision("FULL", run.commitPlanAndRun());
        String lost = " 1 times in :test, and 0 times in the baseline. The baseline does not know this test, but ";
        if (inherited) {
            String why = "p.Base$Cases (run by p.LowerTest) ran 'removed()' 0 times in :test and 1 times in the baseline";
            run.fails("NEW_SKIP: p.Base$Cases (run by p.LowerTest) skipped 'later()'" + lost + why,
                    "NEW_SKIP: p.Base$Cases (run by p.UpperTest) skipped 'later()'" + lost + why);
        } else {
            run.fails("NEW_SKIP: p.UpperTest skipped 'later()'" + lost
                    + "p.UpperTest ran 'removed()' 0 times in :test and 1 times in the baseline");
        }
    }
}
