package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.EngineProject.UPPER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.SLOW_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.ran;
import static com.triumphinteractive.testgate.core.cli.RealRun.testClass;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the baseline ran has to run somewhere, whichever task or class has the test now. */
class OwedTestsTest {

    private static final String DISABLED = "    @org.junit.jupiter.api.Disabled\n";
    private static final String SLOW = "    @org.junit.jupiter.api.Tag(\"slow\")\n";
    private static final String NEW_TEST = "src/test/java/p/NewTest.java";

    @TempDir
    private Path temp;
    private RealRun run;

    private void start(Tasks tasks) throws Exception {
        run = new RealRun(temp, tasks);
    }

    /** Two tests of one class, before one of them moves to a task that the baseline does not know. */
    private void startSplit() throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + RealRun.test("refunds")));
        run.record();
        run.addSlowTask();
    }

    @Test
    void testThatMovesToANewTaskAndIsDisabledIsANewSkip() throws Exception {
        startSplit();
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + SLOW + DISABLED
                + RealRun.test("refunds")));
        run.commitPlanAndRun();
        assertEquals(List.of("smoke() by p.UpperTest"), ran(run.first, "p.UpperTest"));
        assertEquals(List.of("?refunds() by p.UpperTest"), ran(run.second, "p.UpperTest"));
        run.fails("NEW_SKIP: p.UpperTest skipped 'refunds()' 1 times in :slowTest, and 0 times in the baseline.");
    }

    @Test
    void testThatMovesToANewTaskAndRunsThereIsNotLost() throws Exception {
        startSplit();
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + SLOW + RealRun.test("refunds")));
        run.commitPlanAndRun();
        run.passes();

        // Nothing but the tag was edited, so the test still has to run.
        run.without(ran -> ran.name().equals("refunds()"));
        run.fails("FEWER_TESTS: p.UpperTest ran 'refunds()' 0 times in :test, and 1 times in the baseline.");
    }

    /** The test had its tag before, so only the build script changed. */
    @Test
    void newTaskTakesTheTestsThatHadItsTag() throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + SLOW + RealRun.test("refunds")));
        run.write(SLOW_TEST, testClass("SlowTest", "slow", "own"));
        run.record();
        run.addSlowTask();
        run.commitPlanAndRun();
        run.passes();
        run.without(ran -> ran.name().equals("own()"));
        run.fails("TEST_NOT_EXECUTED: p.SlowTest was selected for :slowTest but did not run.",
                "TEST_NOT_EXECUTED: p.SlowTest was selected for :test but did not run.");
    }

    private static final String STORAGE = """
            package p;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            class UpperTest {
                @Test void roundTrip() { new Upper().of("x"); }
                @Nested class Queries { @Test void filter() { new Upper().of("y"); } }
            }
            """;

    /** UpperTest runs its tests itself, and so does LowerTest, which extends it. */
    private void startWithHeir(boolean disabled) throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, STORAGE);
        run.write(LOWER_TEST, (disabled ? "package p;\n@org.junit.jupiter.api.Disabled\n" : "package p;\n")
                + "class LowerTest extends UpperTest { }\n");
        run.record();
        run.write(UPPER_TEST, STORAGE.replace("class UpperTest", "abstract class UpperTest"));
    }

    @Test
    void testsHandedDownToADisabledClassRunNowhere() throws Exception {
        startWithHeir(true);
        run.commitPlanAndRun();
        run.fails("TEST_NOT_EXECUTED: p.UpperTest ran 'roundTrip()' 1 times in :test in the baseline.");
    }

    @Test
    void testsHandedDownToAClassThatRunsThemAreNotLost() throws Exception {
        startWithHeir(false);
        run.commitPlanAndRun();
        run.passes();

        run.withoutRunOf("p.LowerTest", "p.UpperTest$Queries");
        run.fails("FEWER_TESTS: p.UpperTest$Queries (run by p.LowerTest) ran 'filter()' 0 times in :test",
                "TEST_NOT_EXECUTED: p.UpperTest$Queries ran 'filter()' 1 times in :test");
    }

    /** The class that inherits the tests runs one of its own, and a condition turns the inherited ones off. */
    @Test
    void ownTestOfTheClassThatInheritsDoesNotStandForTheInheritedOnes() throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, STORAGE);
        String overrides = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                class LowerTest extends UpperTest {
                    @Test @Disabled @Override void roundTrip() { }
                    @Test void smoke() { new Upper().of("X"); }
                }
                """;
        run.write(LOWER_TEST, overrides);
        run.record();
        run.write(UPPER_TEST, STORAGE.replace("class UpperTest", "abstract class UpperTest"));
        run.commitPlanAndRun();
        assertEquals(List.of("?roundTrip() by p.LowerTest", "smoke() by p.LowerTest"), ran(run.first, "p.LowerTest"));
        run.fails("TEST_NOT_EXECUTED: p.UpperTest ran 'roundTrip()' 1 times in :test in the baseline.");
    }

    @Test
    void twoPartialSubclassesDoNotMakeOneCompleteRun() throws Exception {
        start(Tasks.ONE);
        String parent = testClass("UpperTest", null,
                "    @org.junit.jupiter.api.RepeatedTest(2) void check() { new Upper().of(\"x\"); }\n");
        run.write(UPPER_TEST, parent);
        run.record();
        run.write(UPPER_TEST, parent.replace("class UpperTest", "abstract class UpperTest"));
        run.write(LOWER_TEST, testClass("LowerTest extends UpperTest", null, ""));
        run.write(NEW_TEST, testClass("NewTest extends UpperTest", null, ""));
        run.commitPlanAndRun();
        run.passes();
        run.without(one -> one.name().equals("repetition 2 of 2"));
        run.fails("TEST_NOT_EXECUTED: p.UpperTest ran 'check()' 2 times in :test");
    }

    /** A disabled test of a class that becomes the base class of two new ones was disabled before. */
    @Test
    void disabledTestThatIsHandedDownIsNoNewSkip() throws Exception {
        start(Tasks.ONE);
        String members = RealRun.test("one") + DISABLED + RealRun.test("off");
        run.write(UPPER_TEST, testClass("UpperTest", null, members));
        run.record();
        run.write(UPPER_TEST, testClass("UpperTest", null, members).replace("class", "abstract class"));
        run.write(LOWER_TEST, testClass("LowerTest extends UpperTest", null, ""));
        run.write(NEW_TEST, testClass("NewTest extends UpperTest", null, ""));
        run.commitPlanAndRun();
        assertEquals(List.of("?off() by p.LowerTest", "one() by p.LowerTest"), ran(run.first, "p.LowerTest"));
        run.passes();
    }

    /** The class stays a test class for the graph, because of the nested ones that extend it. */
    @Test
    void testsHandedDownToAStaticNestedClassAreNotLost() throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("one")));
        run.record();
        String nested = "    static class Fast extends UpperTest { }\n    static class Slow extends UpperTest { }\n";
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("one") + nested)
                .replaceFirst("class", "abstract class"));
        run.commitPlanAndRun();
        assertEquals(List.of("one() by p.UpperTest"), ran(run.first, "p.UpperTest$Fast"));
        run.passes();
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("one") + nested.replace("static class",
                "@org.junit.jupiter.api.Disabled static class")).replaceFirst("class", "abstract class"));
        run.commitPlanAndRun();
        run.fails("FEWER_TESTS: p.UpperTest ran 'one()' 0 times in :test, and 1 times in the baseline.");
    }

    /** A test that is deleted while the base class of its class becomes abstract is not owed. */
    @Test
    void testDeletedFromAClassThatBecomesAbstractIsGone() throws Exception {
        startWithHeir(false);
        run.write(UPPER_TEST, STORAGE.replace("class UpperTest", "abstract class UpperTest")
                .replace("    @Test void roundTrip() { new Upper().of(\"x\"); }\n", ""));
        run.commitPlanAndRun();
        run.passes();
    }

    /** The edit gave the test a tag that no task runs. That does not remove it. */
    @Test
    void tagThatNoTaskRunsTakesATestAway() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + RealRun.test("refunds")));
        run.write(SLOW_TEST, testClass("SlowTest", "slow", "own"));
        run.record();
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + SLOW + RealRun.test("refunds")));
        run.commitPlanAndRun();
        run.passes();
        run.without(ran -> ran.name().equals("refunds()"));
        run.fails("FEWER_TESTS: p.UpperTest ran 'refunds()' 0 times in :test, and 1 times in the baseline. The "
                + "method is still there");
    }

    /** A test that becomes one with several invocations has other names in the reports. */
    @ParameterizedTest
    @ValueSource(strings = {"@org.junit.jupiter.api.RepeatedTest(2) void refunds() { new Upper().of(\"x\"); }",
            "@org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = 1) "
                    + "void refunds(int value) { new Upper().of(\"x\"); }",
            "@org.junit.jupiter.api.TestFactory java.util.List<org.junit.jupiter.api.DynamicTest> refunds() { return "
                    + "java.util.List.of(org.junit.jupiter.api.DynamicTest.dynamicTest(\"d\", () -> { })); }"})
    void testWithSeveralInvocationsInThePlaceOfOneIsThere(String test) throws Exception {
        start(Tasks.ONE);
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + RealRun.test("refunds")));
        run.record();
        run.write(UPPER_TEST, testClass("UpperTest", null, RealRun.test("smoke") + "    " + test + "\n"));
        run.commitPlanAndRun();
        run.passes();
    }

    /** A disabled test is renamed with its class, and another class is the only new one. */
    @Test
    void renamedClassStartsWithoutHistory() throws Exception {
        start(Tasks.ONE);
        run.write(RealRun.BASE, RealRun.base("", "inherited"));
        String members = RealRun.test("own") + DISABLED + RealRun.test("off");
        run.write(LOWER_TEST, RealRun.heir("LowerTest", null, members));
        run.record();
        run.delete(LOWER_TEST);
        run.write(NEW_TEST, RealRun.heir("NewTest", null, members));
        run.commitPlanAndRun();
        run.passes();

        run.withoutRunOf("p.NewTest", "p.Base$Cases");
        run.passes();
        assertTrue(run.project.output.contains("removed 'inherited()' of p.Base$Cases (run by p.LowerTest)"));

        run.write(NEW_TEST, RealRun.heir("NewTest", null, DISABLED + members));
        run.commitPlanAndRun();
        run.passes();
        assertTrue(run.project.output.contains("p.NewTest skipped 'own()'"));
    }

    /** The base class is renamed: no test class of its own, but the reports have the names of its nested class. */
    @Test
    void renamedBaseClassStartsWithoutHistory() throws Exception {
        start(Tasks.ONE);
        String base = RealRun.base("", "inherited").replace("        @Test", DISABLED + RealRun.test("off")
                + "        @Test");
        run.write(RealRun.BASE, base);
        run.write(UPPER_TEST, RealRun.heir("UpperTest", null, "own"));
        run.record();
        run.delete(RealRun.BASE);
        run.write("src/test/java/p/Contract.java", base.replace("class Base", "class Contract"));
        run.write(UPPER_TEST, RealRun.heir("UpperTest", null, "own").replace("Base", "Contract"));
        run.commitPlanAndRun();
        assertEquals(List.of("?off() by p.UpperTest", "inherited() by p.UpperTest"),
                ran(run.first, "p.Contract$Cases"));
        run.passes();
        run.withoutRunOf("p.UpperTest", "p.Contract$Cases");
        run.passes();
        assertTrue(run.project.output.contains("removed 'inherited()' of p.Base$Cases (run by p.UpperTest)"));
    }
}
