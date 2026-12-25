package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.EngineProject.Ran;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Changes of the test classes that inherit a {@code @Nested} class: a report names the nested class and not the class
 * that ran it, so a result of it is no evidence for one of them.
 *
 * <p>Every baseline and every checked run is a real run of the JUnit Platform for the sources, with the tag filter or
 * the class directories of its test task. A test takes results away from such a run to show a class that did not run.
 */
class InheritedNestedChangesTest {

    private static final String BASE = "src/test/java/p/Base.java";
    private static final String LOWER_TEST = "src/test/java/p/LowerTest.java";
    private static final String SLOW_TEST = "src/test/java/p/SlowTest.java";
    private static final String NESTED = "p.Base$Cases";

    /** How the project has two test tasks, if it does. */
    private enum Tasks {
        ONE,
        /** {@code :test} leaves out the tag "slow", the other task runs nothing else. Both have the same classes. */
        WITHOUT_SLOW,
        /** {@code :test} runs the tag "fast", the other task the tag "slow". Both have the same classes. */
        FAST_AND_SLOW,
        /** Each task has its source set. */
        SOURCE_SETS
    }

    private EngineProject project;
    private Tasks tasks;
    private List<Ran> first;
    private List<Ran> second;

    @BeforeEach
    void create(@TempDir Path temp) throws Exception {
        project = new EngineProject(temp.toRealPath());
    }

    private void start(Tasks tasks) throws Exception {
        this.tasks = tasks;
        if (tasks == Tasks.WITHOUT_SLOW) {
            project.discovery.put("excludeTags", "[slow]");
        } else if (tasks == Tasks.FAST_AND_SLOW) {
            project.discovery.put("includeTags", "[fast]");
        }
        project.createWithBaseline();
        if (tasks != Tasks.ONE) {
            project.secondTask = ":integrationTest";
            project.splitByTag = tasks != Tasks.SOURCE_SETS;
        }
        if (tasks == Tasks.FAST_AND_SLOW) {
            project.repo.write("src/test/java/p/AdderTest.java", "package p;\n@org.junit.jupiter.api.Tag(\"fast\")\n"
                    + "class AdderTest {\n    @org.junit.jupiter.api.Test void one() { new Adder().add(1, 2); }\n}\n");
        }
    }

    private static String base(String modifier, String... tests) {
        StringBuilder source = new StringBuilder("package p;\nimport org.junit.jupiter.api.Nested;\n"
                + "import org.junit.jupiter.api.Test;\n" + modifier + "abstract class Base {\n    @Nested " + modifier
                + "class Cases {\n");
        for (String test : tests) {
            source.append("        @Test void ").append(test).append("() { new Upper().of(\"x\"); }\n");
        }
        return source.append("    }\n}\n").toString();
    }

    /**
     * @param tag  for the class, or {@code null}
     * @param body the members of the class; {@code own} for a test of its own
     */
    private static String heir(String name, String tag, String body) {
        return "package p;\n" + (tag == null ? "" : "@org.junit.jupiter.api.Tag(\"" + tag + "\")\n") + "class " + name
                + " extends Base {\n" + (body.equals("own")
                        ? "    @org.junit.jupiter.api.Test void own() { new Upper().of(\"x\"); }\n" : body) + "}\n";
    }

    /** Compiles, and runs each test task for real. */
    private void run() throws Exception {
        project.graph();
        switch (tasks) {
            case ONE -> {
                first = project.launchTask(null, null, "test");
                second = null;
            }
            case WITHOUT_SLOW -> {
                first = project.launchTask(null, "slow", "test");
                second = project.launchTask("slow", null, "test", "it");
            }
            case FAST_AND_SLOW -> {
                first = project.launchTask("fast", null, "test");
                second = project.launchTask("slow", null, "test", "it");
            }
            default -> {
                first = project.launchTask(null, null, "test");
                second = project.launchTask(null, null, "it");
            }
        }
    }

    /** Commits, and records a baseline with a real run. */
    private void record() throws Exception {
        project.repo.commit();
        run();
        project.repo.delete("build/results/TEST-p.AdderTest.xml");
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        project.report("build/results", first, true);
        if (second != null) {
            project.report("build/itresults", second, true);
        }
        project.shards(first, second);
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
    }

    /** Plans, runs the tests for real, and writes the results of the classes that the plan selected. */
    private Map<String, Object> planAndRun() throws Exception {
        run();
        Map<String, Object> plan = project.plan();
        Map<String, Object> selected = CanonicalJson.object(plan.get("selectedTests"), "selectedTests");
        first = selected(first, selected.get(":test"));
        if (second != null) {
            second = selected(second, selected.get(":integrationTest"));
        }
        writeResults();
        return plan;
    }

    private static List<Ran> selected(List<Ran> results, Object selected) {
        return results.stream().filter(ran -> CanonicalJson.strings(selected, "selected").contains(ran.runner()))
                .toList();
    }

    private void writeResults() throws Exception {
        project.clearResults();
        project.report("build/results", first, true);
        if (second != null) {
            project.report("build/itresults", second, true);
        }
    }

    /** Takes away what a class ran of the nested class, in both tasks. */
    private void withoutNestedRunOf(String runner) throws Exception {
        first = without(first, runner);
        if (second != null) {
            second = without(second, runner);
        }
        writeResults();
    }

    private static List<Ran> without(List<Ran> results, String runner) {
        List<Ran> kept = new ArrayList<>(results);
        assertTrue(kept.removeIf(ran -> ran.runner().equals(runner) && ran.reportedClass().equals(NESTED))
                || results.stream().noneMatch(ran -> ran.runner().equals(runner)),
                runner + " ran nothing of the nested class");
        return kept;
    }

    /** What ran of the nested class in a task: {@code a() by p.UpperTest}. */
    private static List<String> nested(List<Ran> results) {
        return results.stream().filter(ran -> ran.reportedClass().equals(NESTED))
                .map(ran -> (ran.skipped() ? "?" : "") + ran.name() + " by " + ran.runner()).sorted().toList();
    }

    private void expectProblems(String... problems) throws Exception {
        project.expect(2, "verify", project.verifyRequest());
        for (String problem : problems) {
            assertTrue(project.errors.contains(problem), project.errors);
        }
        Map<String, Object> check = project.checkReceiptRequest();
        check.put("allowDirty", true);
        String verify = project.errors;
        project.expect(2, "check-receipt", check);
        assertTrue(project.errors.contains("RECEIPT_NOT_PASSED"), project.errors);
        project.errors = verify;
    }

    /** One class inherits two tests. A second class that does not run must not pass for two results. */
    @Test
    void newClassThatDoesNotRunFailsAlthoughTheNestedClassHasTwoResults() throws Exception {
        start(Tasks.ONE);
        project.repo.write(BASE, base("", "a", "b"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        record();
        project.repo.write("src/test/java/p/NewTest.java", heir("NewTest", null, ""));
        planAndRun();
        assertEquals(List.of("a() by p.NewTest", "a() by p.UpperTest", "b() by p.NewTest", "b() by p.UpperTest"),
                nested(first));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.NewTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'a()' 1 times in :test", "TEST_NOT_EXECUTED: p.NewTest");
    }

    /** After a typing error in its tag no task runs SlowTest. What UpperTest ran in the other task is not its. */
    @Test
    void classThatNoTaskRunsAfterAnEditOfItsTagFails() throws Exception {
        start(Tasks.FAST_AND_SLOW);
        project.repo.write(BASE, base("", "a", "b"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", "fast", "own"));
        project.repo.write(SLOW_TEST, heir("SlowTest", "slow", ""));
        project.repo.write("src/test/java/p/OtherSlowTest.java", "package p;\n@org.junit.jupiter.api.Tag(\"slow\")\n"
                + "class OtherSlowTest {\n    @org.junit.jupiter.api.Test void two() { new Upper().of(\"x\"); }\n}\n");
        record();
        assertEquals(List.of("a() by p.UpperTest", "b() by p.UpperTest"), nested(first));
        assertEquals(List.of("a() by p.SlowTest", "b() by p.SlowTest"), nested(second));

        project.repo.write(SLOW_TEST, heir("SlowTest", "slwo", ""));
        project.repo.commit();
        Map<String, Object> plan = planAndRun();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(plan), project.output);
        assertEquals(List.of("a() by p.UpperTest", "b() by p.UpperTest"), nested(first));
        assertEquals(List.of(), nested(second));
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'a()' 1 times in :integrationTest and :test together",
                "TEST_NOT_EXECUTED: p.SlowTest");
    }

    /** A class that moves into a task which already has a class of the nested class brings its run along. */
    @Test
    void classThatMovesToTheSourceSetOfAnotherTaskMustRunTheNestedClassThere() throws Exception {
        start(Tasks.SOURCE_SETS);
        project.repo.write("src/main/java/p/Base.java", base("public ", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/SlowTest.java", heir("SlowTest", null, "own"));
        record();
        assertEquals(List.of("inherited() by p.UpperTest"), nested(first));
        assertEquals(List.of("inherited() by p.SlowTest"), nested(second));

        project.repo.git("mv", EngineProject.UPPER_TEST, EngineProject.SECOND_SOURCES + "/p/UpperTest.java");
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("inherited() by p.SlowTest", "inherited() by p.UpperTest"), nested(second));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.UpperTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 1 times in :integrationTest");
    }

    @Test
    void classThatGetsTheTagOfATaskWithAnotherClassMustRunTheNestedClassThere() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        project.repo.write(BASE, base("", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        project.repo.write(SLOW_TEST, heir("SlowTest", "slow", "own"));
        record();

        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", "slow", "own"));
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("inherited() by p.SlowTest", "inherited() by p.UpperTest"), nested(second));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.UpperTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 1 times in :integrationTest");
    }

    /** One of two classes of a task moves to the other task by its tag. Everything ran, in two tasks now. */
    @Test
    void classThatLeavesItsSiblingForAnotherTaskTakesItsRunAlong() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        project.repo.write(BASE, base("", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        project.repo.write(LOWER_TEST, heir("LowerTest", null, "own"));
        project.repo.write(SLOW_TEST, "package p;\n@org.junit.jupiter.api.Tag(\"slow\")\nclass SlowTest {\n"
                + "    @org.junit.jupiter.api.Test void two() { new Upper().of(\"x\"); }\n}\n");
        record();
        assertEquals(List.of("inherited() by p.LowerTest", "inherited() by p.UpperTest"), nested(first));

        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", "slow", "own"));
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("inherited() by p.LowerTest"), nested(first));
        assertEquals(List.of("inherited() by p.UpperTest"), nested(second));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.UpperTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 1 times in :integrationTest and :test together");
    }

    /** A new test in a class of one task: the class of the other task that inherits the same nested class runs too. */
    @Test
    void newTestInAClassOfOneTaskLeavesTheClassOfTheOtherTaskAlone() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        project.repo.write(BASE, base("", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        project.repo.write(SLOW_TEST, heir("SlowTest", "slow", "own"));
        record();

        project.repo.write(SLOW_TEST, heir("SlowTest", "slow", "    @org.junit.jupiter.api.Test void own() { "
                + "new Upper().of(\"x\"); }\n    @org.junit.jupiter.api.Test void extra() { "
                + "new Upper().of(\"y\"); }\n"));
        project.repo.commit();
        Map<String, Object> plan = planAndRun();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest"), ":test", List.of("p.SlowTest", "p.UpperTest")),
                plan.get("selectedTests"));
        assertEquals(List.of("inherited() by p.UpperTest"), nested(first));
        assertEquals(List.of("inherited() by p.SlowTest"), nested(second));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.UpperTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 0 times in :test, and 1 times in the baseline");
    }

    /** A class with a disabled test gets the tag of the other task: its skip moves with it, and is no new one. */
    @Test
    void skipOfAClassThatGetsTheTagOfAnotherTaskMovesWithIt() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        String source = """
                package p;
                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Test @Disabled void off() { }
                }
                """;
        project.repo.write(EngineProject.UPPER_TEST, source);
        project.repo.write(SLOW_TEST, "package p;\n@org.junit.jupiter.api.Tag(\"slow\")\nclass SlowTest {\n"
                + "    @org.junit.jupiter.api.Test void two() { new Upper().of(\"x\"); }\n}\n");
        record();

        String tagged = source.replace("class UpperTest", "@org.junit.jupiter.api.Tag(\"slow\")\nclass UpperTest");
        project.repo.write(EngineProject.UPPER_TEST, tagged);
        project.repo.commit();
        planAndRun();
        assertEquals(3, second.size());
        project.expect(0, "verify", project.verifyRequest());

        // The move must not bring a new skip.
        project.repo.write(EngineProject.UPPER_TEST, tagged.replace("@Test void one()", "@Test @Disabled void one()"));
        project.repo.commit();
        planAndRun();
        expectProblems("NEW_SKIP: p.UpperTest skipped 'one()' 1 times in :integrationTest");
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

    /** Only UpperTest runs the conditional test. */
    private void recordConditionalTest() throws Exception {
        start(Tasks.ONE);
        project.repo.write(BASE, CONDITIONAL_BASE);
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, WITH_EXTRA));
        project.repo.write(LOWER_TEST, heir("LowerTest", null, ""));
        project.repo.write("src/test/java/p/ThirdTest.java", heir("ThirdTest", null, ""));
        record();
        assertEquals(List.of("?conditional() by p.LowerTest", "?conditional() by p.ThirdTest",
                "conditional() by p.UpperTest", "inherited() by p.LowerTest", "inherited() by p.ThirdTest",
                "inherited() by p.UpperTest"), nested(first));
    }

    /** The skip of a class that is gone must not stand in for a new skip of a class that is left. */
    @Test
    void deletedClassThatSkippedATestDoesNotHideANewSkipOfAnotherClass() throws Exception {
        recordConditionalTest();
        project.repo.delete("src/test/java/p/ThirdTest.java");
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("?conditional() by p.LowerTest", "conditional() by p.UpperTest",
                "inherited() by p.LowerTest", "inherited() by p.UpperTest"), nested(first));
        project.expect(0, "verify", project.verifyRequest());

        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("?conditional() by p.LowerTest", "?conditional() by p.UpperTest",
                "inherited() by p.LowerTest", "inherited() by p.UpperTest"), nested(first));
        expectProblems("NEW_SKIP: p.Base$Cases skipped 'conditional()' 2 times in :test");
    }

    /**
     * Two of three classes run the conditional test, and one of them is deleted. The reports cannot say whether the
     * class that is gone ran the test or skipped it, so the run fails, and the message says what to do.
     */
    @Test
    void deletedClassThatRanWhatAnotherClassSkipsCannotBeDecidedAndTheMessageSaysWhatToDo() throws Exception {
        start(Tasks.ONE);
        project.repo.write(BASE, CONDITIONAL_BASE);
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, WITH_EXTRA));
        project.repo.write(LOWER_TEST, heir("LowerTest", null, ""));
        project.repo.write("src/test/java/p/FourthTest.java", heir("FourthTest", null, WITH_EXTRA));
        record();

        project.repo.delete(EngineProject.UPPER_TEST);
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("?conditional() by p.LowerTest", "conditional() by p.FourthTest",
                "inherited() by p.FourthTest", "inherited() by p.LowerTest"), nested(first));
        expectProblems("NEW_SKIP: p.Base$Cases skipped 'conditional()' 1 times in :test",
                "Declare 'conditional()' in the test classes that run it instead of in p.Base$Cases");

        // What the message says: the test moves to the class that runs it.
        project.repo.write(BASE, CONDITIONAL_BASE.replace(
                "        @Test @EnabledIf(\"extra\") void conditional() { new Upper().of(\"y\"); }\n", ""));
        project.repo.write("src/test/java/p/FourthTest.java", heir("FourthTest", null, WITH_EXTRA
                + "    @org.junit.jupiter.api.Test void conditional() { new Upper().of(\"y\"); }\n"));
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("inherited() by p.FourthTest", "inherited() by p.LowerTest"), nested(first));
        project.expect(0, "verify", project.verifyRequest());
    }

    /** A class is renamed, which is a class that is gone and a new one. The new one has to run the nested class. */
    @Test
    void renamedClassMustRunTheNestedClass() throws Exception {
        start(Tasks.ONE);
        project.repo.write(BASE, base("", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, "own"));
        project.repo.write(LOWER_TEST, heir("LowerTest", null, "own"));
        record();

        project.repo.delete(LOWER_TEST);
        project.repo.write("src/test/java/p/RenamedTest.java", heir("RenamedTest", null, "own"));
        project.repo.commit();
        planAndRun();
        assertEquals(List.of("inherited() by p.RenamedTest", "inherited() by p.UpperTest"), nested(first));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.RenamedTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 1 times in :test");
    }

    /**
     * Two tasks, each with one class of the nested class. A change that only the class of one task ran selects the
     * class of the other task too: the results of the nested class are compared for all its classes.
     */
    @Test
    void classOfAnotherTaskThatInheritsTheSameNestedClassIsSelectedToo() throws Exception {
        start(Tasks.WITHOUT_SLOW);
        project.repo.write(BASE, base("", "inherited"));
        project.repo.write(EngineProject.UPPER_TEST, heir("UpperTest", null, ""));
        project.repo.write(SLOW_TEST, heir("SlowTest", "slow", ""));
        project.repo.commit();
        run();
        project.repo.delete("build/results/TEST-p.AdderTest.xml");
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        project.report("build/results", first, true);
        project.report("build/itresults", second, true);
        project.shards(first, second);
        // Of the two, only SlowTest ran Adder.
        Map<String, Object> shard = new TreeMap<>(project.json("build/shards/worker-2-1.json"));
        shard.put("tests", Map.of("p.SlowTest", List.of("p/Adder", "p/Upper")));
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-2-1.json"), shard);
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();

        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        Map<String, Object> plan = planAndRun();
        assertEquals("SCOPED", plan.get("decision"), project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest"), ":test", List.of("p.AdderTest", "p.UpperTest")),
                plan.get("selectedTests"));
        assertEquals("SHARED_RESULTS", CanonicalJson.object(CanonicalJson.object(plan.get("testReasons"),
                "testReasons").get("p.UpperTest"), "reason").get("code"));
        project.expect(0, "verify", project.verifyRequest());

        withoutNestedRunOf("p.UpperTest");
        expectProblems("FEWER_TESTS: p.Base$Cases ran 'inherited()' 0 times in :test, and 1 times in the baseline");
    }
}
