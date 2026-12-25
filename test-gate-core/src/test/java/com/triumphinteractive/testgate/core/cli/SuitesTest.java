package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.RealRun.ran;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A suite class beside its member classes in one test task, run with the engines of JUnit 4 and of the JUnit Platform
 * suites. Each member runs twice, once on its own and once in the suite, and a report names it both times. The suite
 * is a test class like any other: it is recorded, selected, and checked with what it ran.
 */
class SuitesTest {

    private static final String LOWER_TEST = RealRun.LOWER_TEST;
    private static final String SUITE = "src/test/java/p/AllSuite.java";

    /** The two kinds of suites. */
    enum Kind {
        JUNIT_4("package p;\n@org.junit.runner.RunWith(org.junit.runners.Suite.class)\n"
                + "@org.junit.runners.Suite.SuiteClasses({LowerTest.class, OtherTest.class})\n"
                + "public class AllSuite { }\n",
                "@org.junit.Test public", "a"),
        PLATFORM("package p;\n@org.junit.platform.suite.api.Suite\n"
                + "@org.junit.platform.suite.api.SelectClasses({LowerTest.class, OtherTest.class})\n"
                + "public class AllSuite { }\n", "@org.junit.jupiter.api.Test public", "a()");

        private final String suite;
        private final String test;
        /** How a report names the test {@code a}. */
        private final String name;

        Kind(String suite, String test, String name) {
            this.suite = suite;
            this.test = test;
            this.name = name;
        }

        String member(String simpleName, String... tests) {
            StringBuilder source = new StringBuilder("package p;\npublic class " + simpleName + " {\n");
            for (String one : tests) {
                source.append("    ").append(test).append(" void ").append(one)
                        .append("() { new Upper().of(\"x\"); }\n");
            }
            return source.append("}\n").toString();
        }
    }

    @TempDir
    private Path temp;
    private RealRun run;

    private void start(boolean filePerRun) throws Exception {
        run = new RealRun(temp, Tasks.ONE);
        run.filePerRun = filePerRun;
        for (String library : System.getProperty("testgate.suiteEngines").split(File.pathSeparator)) {
            run.project.libraries.add(Path.of(library));
        }
    }

    private void suiteOf(Kind kind) throws Exception {
        run.write(LOWER_TEST, kind.member("LowerTest", "a"));
        run.write("src/test/java/p/OtherTest.java", kind.member("OtherTest", "a"));
        run.write(SUITE, kind.suite);
        run.delete(EngineProject.UPPER_TEST);
    }

    private Map<String, Object> methods(String test) throws Exception {
        Map<String, Object> inventory = CanonicalJson.object(run.project.json(".test-gate/baseline/coverage.json")
                .get("inventory"), "inventory");
        return CanonicalJson.object(CanonicalJson.object(CanonicalJson.object(inventory.get(":test"), ":test")
                .get(test), test).get("methods"), "methods");
    }

    private static Object selected(Map<String, Object> plan) {
        return CanonicalJson.object(plan.get("selectedTests"), "selectedTests").get(":test");
    }

    @ParameterizedTest
    @CsvSource({"JUNIT_4, true", "JUNIT_4, false", "PLATFORM, true", "PLATFORM, false"})
    void suiteAndItsMembersHaveTheirOwnResults(Kind kind, boolean filePerRun) throws Exception {
        start(filePerRun);
        suiteOf(kind);
        run.record();
        String a = kind.name;
        assertEquals(List.of(a + " by p.AllSuite", a + " by p.LowerTest"), ran(run.first, "p.LowerTest"));
        assertEquals(Map.of("p.LowerTest", Map.of(a, 1L), "p.OtherTest", Map.of(a, 1L)), methods("p.AllSuite"));
        assertEquals(Map.of("p.LowerTest", Map.of(a, 1L)), methods("p.LowerTest"));
        assertEquals(Map.of("p.OtherTest", Map.of(a, 1L)), methods("p.OtherTest"));

        run.editUpper();
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(List.of("p.AllSuite", "p.LowerTest", "p.OtherTest"), selected(plan));
        run.passes();
        List<Ran> both = run.first;
        run.without(ran -> ran.runner().equals("p.LowerTest"));
        run.fails("TEST_NOT_EXECUTED: p.LowerTest was selected for :test but did not run.");
        run.first = both;
        run.without(ran -> ran.runner().equals("p.AllSuite"));
        run.fails("TEST_NOT_EXECUTED: p.AllSuite was selected for :test but did not run.");
        run.first = both;
        run.withoutRunOf("p.AllSuite", "p.LowerTest");
        run.fails("FEWER_TESTS: p.LowerTest (run by p.AllSuite) ran '" + a + "' 0 times in :test, and 1 times in the "
                + "baseline.", "FEWER_TESTS: p.AllSuite ran 1 tests in :test, and 2 in the baseline.");
    }

    @ParameterizedTest
    @CsvSource({"JUNIT_4, true", "PLATFORM, false"})
    void newTestOfAMemberSelectsTheSuite(Kind kind, boolean filePerRun) throws Exception {
        start(filePerRun);
        suiteOf(kind);
        run.record();
        run.write(LOWER_TEST, kind.member("LowerTest", "a", "b"));
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(List.of("p.AllSuite", "p.LowerTest"), selected(plan));
        assertEquals(4, ran(run.first, "p.LowerTest").size());
        run.passes();
    }

    /** The suite runs its members with their failures, and so does each member on its own. */
    @ParameterizedTest
    @ValueSource(strings = {"JUNIT_4", "PLATFORM"})
    void failureInASuiteIsThatOfTheSuite(Kind kind) throws Exception {
        start(true);
        suiteOf(kind);
        run.record();
        run.editUpper();
        run.commitPlanAndRun();
        run.first = run.first.stream().map(ran -> ran.runner().equals("p.AllSuite")
                && ran.reportedClass().equals("p.LowerTest") ? new Ran(ran.classes(), ran.name(), null, false, true)
                : ran).toList();
        run.writeResults();
        run.fails("TEST_FAILED: p.AllSuite failed in :test.");
    }

    @Test
    void enclosedRunsItsMemberClasses() throws Exception {
        start(true);
        String source = "package p;\n@org.junit.runner.RunWith(org.junit.experimental.runners.Enclosed.class)\n"
                + "public class LowerTest {\n    public static class Part {\n"
                + "        @org.junit.Test public void a() { new Upper().of(\"x\"); }\n    }\n}\n";
        run.write(LOWER_TEST, source);
        run.record();
        String part = "p.LowerTest$Part";
        Map<String, Object> before = methods("p.LowerTest");
        assertEquals(Set.of(part), before.keySet());
        run.editUpper();
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"), run.project.output);
        assertEquals(List.of("p.LowerTest", "p.UpperTest"), selected(plan));
        run.passes();
        run.without(ran -> ran.runner().equals("p.LowerTest"));
        run.fails("TEST_NOT_EXECUTED: p.LowerTest was selected for :test but did not run.");
    }

    /** A recorder that names the member classes and not the suite does not agree with the test owners. */
    @Test
    void recordingThatNamesTheMembersOfASuiteIsNoBaseline() throws Exception {
        start(true);
        suiteOf(Kind.PLATFORM);
        // Here only the suite runs: the members do not have the names that the task looks for.
        run.project.repo.commit();
        run.run();
        run.first = run.first.stream().filter(ran -> !Set.of("p.LowerTest", "p.OtherTest").contains(ran.runner()))
                .toList();
        run.recordResults();
        Map<String, Object> shard = new TreeMap<>(run.project.json("build/shards/worker-1-1.json"));
        Map<String, Object> tests = new TreeMap<>(CanonicalJson.object(shard.get("tests"), "tests"));
        tests.put("p.LowerTest", tests.remove("p.AllSuite"));
        shard.put("tests", tests);
        CanonicalJson.writeFile(run.project.root.resolve("build/shards/worker-1-1.json"), shard);
        run.project.expect(2, "merge", run.project.mergeRequest());
        assertTrue(run.project.errors.contains("Test class p.AllSuite of :test ran but is in no shard. It ran tests of "
                + "p.LowerTest, p.OtherTest."), run.project.errors);
        assertTrue(run.project.errors.contains("Test class p.LowerTest of :test is in a shard but has no result"),
                run.project.errors);
    }
}
