package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.RealRun.BASE;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.SLOW_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.base;
import static com.triumphinteractive.testgate.core.cli.RealRun.heir;
import static com.triumphinteractive.testgate.core.cli.RealRun.ran;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Test classes that inherit a {@code @Nested} class from a base class. JUnit runs the nested class once for each of
 * them, and a report names it as it is declared: {@code p.Base$Cases}. The test owners say which test class ran it.
 *
 * <p>Tests with a parameter run with the reports of Gradle 9.9.4, which has a file for each run of the nested class,
 * and with those of Gradle 9.0.0, which has one file with a test case for every run.
 */
class InheritedNestedTest {

    private static final String NESTED = "p.Base$Cases";

    @TempDir
    private Path temp;
    private RealRun run;

    private void start(Tasks tasks) throws Exception {
        run = new RealRun(temp, tasks);
    }

    private Map<String, Object> inventory() throws Exception {
        Map<String, Object> coverage = run.project.json(".test-gate/baseline/coverage.json");
        return CanonicalJson.object(CanonicalJson.object(coverage.get("inventory"), "inventory").get(":test"), ":test");
    }

    private Map<String, Object> methods(String test, String member) throws Exception {
        return CanonicalJson.object(CanonicalJson.object(inventory().get(test), test).get(member), member);
    }

    private static Object selected(Map<String, Object> plan) {
        return CanonicalJson.object(plan.get("selectedTests"), "selectedTests").get(":test");
    }

    @Test
    void classThatOnlyInheritsItsTestsHasTheResultsOfTheNestedClass() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "inherited", "second"));
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        run.record();
        assertEquals(Set.of("p.AdderTest", "p.UpperTest"), inventory().keySet());
        assertEquals(Map.of(NESTED, Map.of("inherited()", 1L, "second()", 1L)), methods("p.UpperTest", "methods"));

        run.editUpper();
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(List.of("p.UpperTest"), selected(plan));
        run.passes();
        run.without(ran -> ran.name().equals("second()"));
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.UpperTest) ran 'second()' 0 times in :test, and 1 times in the "
                + "baseline.", "FEWER_TESTS: p.UpperTest ran 1 tests in :test, and 2 in the baseline.");
        run.without(ran -> ran.runner().equals("p.UpperTest"));
        run.fails("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run.");
    }

    /** Of the three classes only UpperTest ran Adder, so a change of Adder needs only UpperTest. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eachClassHasItsOwnRunOfTheNestedClass(boolean filePerRun) throws Exception {
        start(Tasks.ONE);
        run.filePerRun = filePerRun;
        run.write(BASE, base("", "inherited"));
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(LOWER_TEST, heir("LowerTest", null, "own"));
        run.write("src/test/java/p/OnlyNestedTest.java", heir("OnlyNestedTest", null, ""));
        run.project.repo.commit();
        run.run();
        run.recordResults();
        Map<String, Object> shard = new TreeMap<>(run.project.json("build/shards/worker-1-1.json"));
        Map<String, Object> tests = new TreeMap<>(CanonicalJson.object(shard.get("tests"), "tests"));
        List<Object> ofUpper = new ArrayList<>(CanonicalJson.array(tests.get("p.UpperTest"), "p.UpperTest"));
        ofUpper.addFirst("p/Adder");
        tests.put("p.UpperTest", ofUpper);
        shard.put("tests", tests);
        CanonicalJson.writeFile(run.project.root.resolve("build/shards/worker-1-1.json"), shard);
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();
        assertEquals(Set.of("p.AdderTest", "p.LowerTest", "p.OnlyNestedTest", "p.UpperTest"), inventory().keySet());
        for (String heir : List.of("p.LowerTest", "p.OnlyNestedTest", "p.UpperTest")) {
            assertEquals(Map.of("inherited()", 1L), methods(heir, "methods").get(NESTED), heir);
        }

        run.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(List.of("p.AdderTest", "p.UpperTest"), selected(plan));
        assertEquals(List.of("inherited() by p.UpperTest"), ran(run.first, NESTED));
        run.passes();
        run.withoutRunOf("p.UpperTest", NESTED);
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.UpperTest) ran 'inherited()' 0 times in :test, and 1 times in "
                + "the baseline.", "FEWER_TESTS: p.UpperTest ran 1 tests in :test, and 2 in the baseline.");

        // The run of another class is no run of this one, however many there are, and it was not selected.
        run.first = new ArrayList<>(run.first);
        run.first.add(new Ran(List.of("p.LowerTest", NESTED), "inherited()", null, false, false));
        run.writeResults();
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.UpperTest)", "FEWER_TESTS: p.UpperTest ran 1 tests",
                "UNSELECTED_TEST_EXECUTED: p.LowerTest ran in :test but was not selected.",
                "FEWER_TESTS: p.LowerTest ran 'own()' 0 times", "FEWER_TESTS: p.LowerTest ran 1 tests");
    }

    @Test
    void failureOfANestedTestIsThatOfTheClassThatRanIt() throws Exception {
        start(Tasks.ONE);
        run.write(BASE, base("", "inherited"));
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();
        run.editUpper();
        run.commitPlanAndRun();
        run.project.clearResults();
        run.project.report("Base$Cases", "!inherited()", "inherited()");
        run.project.owner("UpperTest", "Base$Cases", "inherited()");
        run.project.owner("LowerTest", "Base$Cases", "!inherited()");
        run.fails("TEST_FAILED: p.LowerTest failed in :test.");
    }

    @Test
    void newClassMaySkipWhatTheOthersSkip() throws Exception {
        start(Tasks.ONE);
        String base = base("", "inherited", "off");
        run.write(BASE, base.replace("@Test void off", "@org.junit.jupiter.api.Disabled @Test void off"));
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        run.record();
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.commitPlanAndRun();
        assertTrue(ran(run.first, NESTED).contains("?off() by p.LowerTest"));
        run.passes();
        assertTrue(run.project.output.contains("Note: p.Base$Cases (run by p.LowerTest) skipped 'off()' 1 times in "
                + ":test. The baseline does not know this test"), run.project.output);
    }

    /** The two tasks have the same classes. One leaves out the tag "slow", the other one runs nothing else. */
    @Test
    void classesOfTwoTasksInheritTheSameNestedClass() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        run.write(BASE, base("", "inherited"));
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        run.write(SLOW_TEST, heir("SlowTest", "slow", "own"));
        run.record();
        assertEquals(Set.of("p.AdderTest", "p.UpperTest"), inventory().keySet());

        // An edit of the base class: now nothing proves any more which task leaves which class out.
        run.write(BASE, base("", "inherited", "added"));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest", "p.UpperTest"),
                ":test", List.of("p.SlowTest", "p.UpperTest")), plan.get("selectedTests"));
        run.passes();
        run.without(ran -> ran.runner().equals("p.SlowTest") && ran.name().equals("inherited()"));
        run.fails("FEWER_TESTS: p.Base$Cases (run by p.SlowTest) ran 'inherited()' 0 times in :integrationTest");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void baseClassThatRunsItselfSharesItsNestedClassWithASubclass(boolean filePerRun) throws Exception {
        start(Tasks.ONE);
        run.filePerRun = filePerRun;
        String nested = "p.ConcreteBaseTest$Cases";
        run.write("src/test/java/p/ConcreteBaseTest.java", base("", "inherited").replace("abstract class Base {\n",
                "class ConcreteBaseTest {\n" + RealRun.test("own")));
        String child = "src/test/java/p/ConcreteChildTest.java";
        run.write(child, "package p;\nclass ConcreteChildTest extends ConcreteBaseTest {\n}\n");
        run.record();
        assertEquals(List.of("inherited() by p.ConcreteBaseTest", "inherited() by p.ConcreteChildTest"),
                ran(run.first, nested));
        assertEquals(Map.of("p.ConcreteChildTest", Map.of("own()", 1L), nested, Map.of("inherited()", 1L)),
                methods("p.ConcreteChildTest", "methods"));

        run.write(child, "package p;\nclass ConcreteChildTest extends ConcreteBaseTest {\n" + RealRun.test("more")
                + "}\n");
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        run.passes();
        run.withoutRunOf("p.ConcreteChildTest", nested);
        run.fails("FEWER_TESTS: p.ConcreteBaseTest$Cases (run by p.ConcreteChildTest) ran 'inherited()' 0 times");
    }

    @Test
    void memberClassOfAnInterfaceRunsOnItsOwn() throws Exception {
        start(Tasks.ONE);
        run.write("src/test/java/p/Shared.java", base("", "fromInterface")
                .replace("abstract class Base", "interface Shared"));
        run.write("src/test/java/p/SharedTest.java", "package p;\nclass SharedTest implements Shared {\n"
                + RealRun.test("own") + "}\n");
        run.record();
        assertEquals(List.of("fromInterface() by p.Shared"), ran(run.first, "p.Shared$Cases"));
        assertEquals(Set.of("p.AdderTest", "p.Shared", "p.SharedTest", "p.UpperTest"), inventory().keySet());
        run.editUpper();
        run.commitPlanAndRun();
        run.passes();
    }

    /** What Gradle calls composite and what ended without a child. Only the test owners have all of it. */
    private static final String CHILDLESS_BASE = """
            package p;
            import java.util.List;
            import org.junit.jupiter.api.Assumptions;
            import org.junit.jupiter.api.Disabled;
            import org.junit.jupiter.api.DynamicTest;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.TestFactory;
            import org.junit.jupiter.params.Parameter;
            import org.junit.jupiter.params.ParameterizedClass;
            import org.junit.jupiter.params.ParameterizedTest;
            import org.junit.jupiter.params.provider.ValueSource;
            abstract class Base {
                boolean aborts() { return false; }
                @Nested class Cases {
                    @Test void inherited() { new Upper().of("x"); }
                    @TestFactory List<DynamicTest> empty() { return List.of(); }
                    @TestFactory List<DynamicTest> factory() {
                        Assumptions.assumeFalse(aborts());
                        return List.of();
                    }
                    @Disabled @ParameterizedTest(name = "shown") @ValueSource(ints = {1, 2}) void check(int value) { }
                }
                @Nested @Disabled @ParameterizedClass @ValueSource(ints = {1, 2}) class Off {
                    @Parameter int value;
                    @Test void never() { }
                }
            }
            """;
    private static final String ABORTS = "    boolean aborts() { return true; }\n";

    /**
     * The factory aborts for one class and then for the other one. The reports are the same in both runs, and they
     * have no test for either.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void skipOfAContainerWithoutAChildThatChangesTheClassIsANewOne(boolean filePerRun) throws Exception {
        start(Tasks.ONE);
        run.filePerRun = filePerRun;
        run.write(BASE, CHILDLESS_BASE);
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ABORTS));
        run.write(LOWER_TEST, heir("LowerTest", null, ""));
        run.record();
        assertEquals(List.of("?check(int) by p.LowerTest", "?check(int) by p.UpperTest", "?factory() by p.UpperTest",
                "empty() by p.LowerTest", "empty() by p.UpperTest", "factory() by p.LowerTest",
                "inherited() by p.LowerTest", "inherited() by p.UpperTest"), ran(run.first, NESTED));
        assertEquals(Map.of(NESTED, Map.of("inherited()", 1L, "empty()", 1L)), methods("p.UpperTest", "methods"));
        assertEquals(Map.of(NESTED, Map.of("factory()", 1L, "check(int)", 1L), "p.Base$Off", Map.of("Off", 1L)),
                methods("p.UpperTest", "skippedMethods"));

        run.editUpper();
        run.commitPlanAndRun();
        run.passes();
        run.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        run.write(LOWER_TEST, heir("LowerTest", null, ABORTS));
        run.commitPlanAndRun();
        run.fails("NEW_SKIP: p.Base$Cases (run by p.LowerTest) skipped 'factory()' 1 times in :test, and 0 times in "
                + "the baseline.");
    }

    /** Gradle calls a disabled {@code @ParameterizedClass} a success, and Gradle 9.0.0 does not report it at all. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void parameterizedClassThatIsDisabledLosesItsTests(boolean filePerRun) throws Exception {
        start(Tasks.ONE);
        run.filePerRun = filePerRun;
        String nested = """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.Parameter;
                import org.junit.jupiter.params.ParameterizedClass;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @Test void own() { new Upper().of("x"); }
                    @Nested @ParameterizedClass @ValueSource(ints = {1, 2}) class Each {
                        @Parameter int value;
                        @Test void each() { new Upper().of("y"); }
                    }
                }
                """;
        String outer = """
                package p;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.Parameter;
                import org.junit.jupiter.params.ParameterizedClass;
                import org.junit.jupiter.params.provider.ValueSource;
                @ParameterizedClass @ValueSource(ints = {1, 2}) class LowerTest {
                    @Parameter int value;
                    @Test void each() { new Upper().of("y"); }
                }
                """;
        run.write(EngineProject.UPPER_TEST, nested);
        run.write(LOWER_TEST, outer);
        run.record();
        assertEquals(Map.of("p.UpperTest", Map.of("own()", 1L), "p.UpperTest$Each", Map.of("each()", 2L)),
                methods("p.UpperTest", "methods"));

        String off = "@org.junit.jupiter.api.Disabled @ParameterizedClass @V";
        run.write(EngineProject.UPPER_TEST, nested.replace("@ParameterizedClass @V", off));
        run.write(LOWER_TEST, outer.replace("@ParameterizedClass @V", off));
        run.commitPlanAndRun();
        run.fails("NEW_SKIP: p.UpperTest$Each skipped 'Each' 1 times in :test, and 0 times in the baseline.",
                "NEW_SKIP: p.LowerTest skipped 'LowerTest' 1 times in :test, and 0 times in the baseline.",
                "FEWER_TESTS: p.UpperTest$Each ran 'each()' 0 times in :test, and 2 times in the baseline.",
                "FEWER_TESTS: p.LowerTest ran 'each()' 0 times in :test, and 2 times in the baseline.");

        // A project that has such classes from the start is an ordinary one.
        run.record();
        run.editUpper();
        run.commitPlanAndRun();
        run.passes();
    }
}
