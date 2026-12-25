package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A class that ran tests in the baseline, still exists, and rightly has no result in its task any more: it has no test
 * any more, or its tests run in another task now.
 */
class ClassWithoutResultTest {

    private static final String SLOW_TEST = EngineProject.SECOND_SOURCES + "/p/SlowTest.java";

    private EngineProject project;

    @BeforeEach
    void create(@TempDir Path temp) throws Exception {
        project = new EngineProject(temp.toRealPath());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classMadeAbstractWithANewSubclassNeedsNoResult(boolean appendOnly) throws Exception {
        project.policy.put("enforceAppendOnlyTestEdits", appendOnly);
        project.createWithBaseline();
        project.repo.write(EngineProject.UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                abstract class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                }
                """);
        project.repo.write("src/test/java/p/UpperCaseTest.java", "package p;\nclass UpperCaseTest extends UpperTest {\n}\n");
        project.repo.commit();
        project.graph();
        assertEquals(List.of("p.UpperCaseTest one()"), project.launch("UpperCaseTest"));
        Map<String, Object> plan = project.plan();
        assertEquals(appendOnly ? List.of("TEST_WEAKENED") : List.of(), EngineProject.codes(plan), project.output);
        assertEquals(Map.of(":test", appendOnly ? List.of("p.AdderTest", "p.UpperCaseTest") : List.of("p.UpperCaseTest")),
                plan.get("selectedTests"));
        project.clearResults();
        if (appendOnly) {
            project.report("AdderTest", "one()");
        }
        project.report("UpperCaseTest", "one()");
        project.expect(0, "verify", project.verifyRequest());

        // The subclass is a test class like any other.
        project.repo.delete("build/results/TEST-p.UpperCaseTest.xml");
        project.expectRefusedReceipt("TEST_NOT_EXECUTED: p.UpperCaseTest");
    }

    private static final String LEFT_BEHIND = "TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run. "
            + "It still has tests, or a base class from a library that can have some, and no test class runs them: the "
            + "class cannot run on its own, for example because it is abstract, and no test class extends it. Add a "
            + "subclass, or delete the class or its tests.";

    @ParameterizedTest
    @CsvSource({"true, true", "true, false", "false, true", "false, false"})
    void classMadeAbstractWithoutASubclassLostItsTests(boolean appendOnly, boolean inherited) throws Exception {
        project.policy.put("enforceAppendOnlyTestEdits", appendOnly);
        project.createWithBaseline();
        String test = EngineProject.test("Upper", "one", "new Upper().of(\"x\");");
        if (inherited) {
            // Another class runs the same tests, but that is a run of its own.
            project.repo.write("src/test/java/p/Base.java", test.replace("class UpperTest", "abstract class Base"));
            project.repo.write("src/test/java/p/OtherTest.java", "package p;\nclass OtherTest extends Base { }\n");
            test = "package p;\nclass UpperTest extends Base { }\n";
            project.repo.write(EngineProject.UPPER_TEST, test);
            project.repo.commit();
            project.graph();
            List<EngineProject.Ran> results = project.launchTask(null, null, "test");
            project.repo.delete("build/results/TEST-p.UpperTest.xml");
            project.report("build/results", results, true);
            project.shards(results, null);
            project.expect(0, "merge", project.mergeRequest());
        }
        project.repo.commit();
        project.repo.write(EngineProject.UPPER_TEST, test.replace("class UpperTest", "abstract class UpperTest"));
        project.repo.commit();
        project.graph();
        project.plan();
        project.clearResults();
        project.report("build/results", project.launchTask(null, null, "test").stream()
                .filter(ran -> appendOnly).toList(), true);
        project.expectRefusedReceipt(LEFT_BEHIND);

        project.repo.delete(EngineProject.UPPER_TEST);
        project.repo.commit();
        project.graph();
        List<EngineProject.Ran> results = project.launchTask(null, null, "test");
        project.plan();
        project.clearResults();
        project.report("build/results", results.stream().filter(ran -> appendOnly).toList(), true);
        project.expect(0, "verify", project.verifyRequest());
    }

    /** Nothing in the project says which tests a base class from a library has. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classWithTheTestsOfALibraryMadeAbstractLostThem(boolean appendOnly) throws Exception {
        project.policy.put("enforceAppendOnlyTestEdits", appendOnly);
        project.createWithBaseline();
        project.library("contract", "q/Contract.java", "package q;\npublic abstract class Contract {\n"
                + "    @org.junit.jupiter.api.Test void one() { }\n}\n");
        project.repo.write(EngineProject.UPPER_TEST, "package p;\nclass UpperTest extends q.Contract { }\n");
        project.repo.commit();
        project.graph();
        List<EngineProject.Ran> results = project.launchTask(null, null, "test");
        project.repo.delete("build/results/TEST-p.UpperTest.xml");
        project.report("build/results", results, true);
        project.shards(results, null);
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
        project.repo.write(EngineProject.UPPER_TEST, "package p;\nabstract class UpperTest extends q.Contract { }\n");
        project.repo.commit();
        project.graph();
        project.plan();
        project.clearResults();
        project.report("build/results", project.launchTask(null, null, "test").stream()
                .filter(ran -> appendOnly).toList(), true);
        project.expectRefusedReceipt(LEFT_BEHIND);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classThatLostItsLastTestAndStaysNeedsNoResult(boolean appendOnly) throws Exception {
        project.policy.put("enforceAppendOnlyTestEdits", appendOnly);
        project.createWithBaseline();
        project.repo.write(EngineProject.UPPER_TEST,
                "package p;\nclass UpperTest {\n    static String sample() { return new Upper().of(\"x\"); }\n}\n");
        project.repo.commit();
        project.graph();
        assertEquals(List.of(), project.launch("UpperTest"));
        Map<String, Object> plan = project.plan();
        assertEquals(appendOnly ? List.of("TEST_WEAKENED") : List.of(), EngineProject.codes(plan), project.output);
        assertEquals(Map.of(":test", appendOnly ? List.of("p.AdderTest") : List.of()), plan.get("selectedTests"));
        project.clearResults();
        if (appendOnly) {
            project.report("AdderTest", "one()");
        }
        project.expect(0, "verify", project.verifyRequest());
    }

    /**
     * A class whose only test is a factory without tests starts and runs nothing. Gradle 9.4.1 and 9.9.4 report the
     * method as one test. Gradle 9.0.0 writes no report for the class, but the test owners have the method.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void classWithAnEmptyTestFactory(boolean reported) throws Exception {
        project.createWithBaseline();
        project.repo.write("src/test/java/p/EmptyFactoryTest.java", """
                package p;
                import java.util.List;
                import org.junit.jupiter.api.DynamicTest;
                import org.junit.jupiter.api.TestFactory;
                class EmptyFactoryTest {
                    @TestFactory List<DynamicTest> none() { new Upper().of("x"); return List.of(); }
                }
                """);
        project.repo.commit();
        project.graph();
        project.shard(Map.of("AdderTest", List.of("Adder"), "UpperTest", List.of("Upper"),
                "EmptyFactoryTest", List.of("Upper")));
        // Neither the reports nor the test owners know it, as after a worker that was killed.
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("Test class p.EmptyFactoryTest of :test is in a shard but has no result: it "
                + "started, and nothing says what it ran. Give it a test, or leave it out of the task."),
                project.errors);

        project.report("build/results", project.launchTask(null, null, "test"), reported);
        assertEquals(reported, Files.exists(project.root.resolve("build/results/TEST-p.EmptyFactoryTest.xml")));
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.trim().toUpperCase(); } }\n");
        project.graph();
        assertEquals(Map.of(":test", List.of("p.EmptyFactoryTest", "p.UpperTest")),
                project.plan().get("selectedTests"));
        project.clearResults();
        project.report("UpperTest", "one()");
        project.expectRefusedReceipt("TEST_NOT_EXECUTED: p.EmptyFactoryTest");
        project.clearResults();
        project.report("build/results", project.launchTask(null, null, "test").stream()
                .filter(ran -> !ran.runner().equals("p.AdderTest")).toList(), reported);
        project.expect(0, "verify", project.verifyRequest());
    }

    /** Two tasks with the same classes: {@code :test} leaves out the tag "slow", the other one runs nothing else. */
    private void recordSplitByTag(String upperTest) throws Exception {
        project.discovery.put("excludeTags", "[slow]");
        project.createWithBaseline();
        project.secondTask = ":integrationTest";
        project.splitByTag = true;
        project.repo.write(SLOW_TEST, """
                package p;
                @org.junit.jupiter.api.Tag("slow")
                class SlowTest { @org.junit.jupiter.api.Test void two() { new Upper().of("x"); } }
                """);
        Map<String, Object> slow = new TreeMap<>(Map.of("p.SlowTest", List.of("p/Upper")));
        if (upperTest != null) {
            project.repo.write(EngineProject.UPPER_TEST, upperTest);
            project.reportSecond("UpperTest", "two()");
            slow.put("p.UpperTest", List.of("p/Upper"));
        }
        project.repo.commit();
        project.graph();
        project.shard("Adder", "Upper");
        Map<String, Object> second = new TreeMap<>(project.json("build/shards/worker-1-1.json"));
        second.put("task", project.secondTask);
        second.put("tests", slow);
        CanonicalJson.writeFile(project.root.resolve("build/shards/worker-2-1.json"), second);
        project.reportSecond("SlowTest", "two()");
        project.repo.write("build/itrecorded", "recording\n");
        project.expect(0, "merge", project.mergeRequest());
        project.repo.commit();
        assertEquals(Map.of(":integrationTest", List.of(), ":test", List.of()), project.plan().get("selectedTests"));
    }

    @Test
    void classThatGetsTheTagOfAnotherTaskMustRunThere() throws Exception {
        recordSplitByTag(null);
        project.repo.write(EngineProject.UPPER_TEST, """
                package p;
                import org.junit.jupiter.api.Test;
                @org.junit.jupiter.api.Tag("slow")
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                }
                """);
        project.repo.commit();
        project.graph();
        assertEquals(1, project.launchTagged(false, "test").getTestsSucceededCount());
        assertEquals(2, project.launchTagged(true, "test", "it").getTestsSucceededCount());
        Map<String, Object> plan = project.plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(plan), project.output);
        assertEquals(Map.of(":integrationTest", List.of("p.SlowTest", "p.UpperTest"),
                ":test", List.of("p.AdderTest", "p.UpperTest")), plan.get("selectedTests"));
        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("SlowTest", "two()");
        project.reportSecond("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        assertTrue(project.output.contains("Note: p.UpperTest did not run in :test"), project.output);

        // The other task ran another test than the one of the baseline.
        project.reportSecond("UpperTest", "other()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run. The "
                + "plan names an edit of its sources, which explains a class whose tests run in another test task now. "
                + "But p.UpperTest ran 'one()' 0 times in the other tasks, and 1 times in the baseline."),
                project.errors);
        // No task ran it.
        project.repo.delete("build/itresults/TEST-p.UpperTest.xml");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run. The "
                + "plan names an edit of its sources, which explains a class whose tests run in another test task now. "
                + "But no other task has a result of it."), project.errors);
    }

    /** The class is in the source set of the second task only, so without its tag no task runs it. */
    @Test
    void classThatLosesItsTagAndRunsNowhereFails() throws Exception {
        recordSplitByTag(null);
        project.repo.write(SLOW_TEST, """
                package p;
                class SlowTest { @org.junit.jupiter.api.Test void two() { new Upper().of("x"); } }
                """);
        project.repo.commit();
        project.graph();
        assertEquals(2, project.launchTagged(false, "test").getTestsSucceededCount());
        assertEquals(0, project.launchTagged(true, "test", "it").getTestsFoundCount());
        Map<String, Object> plan = project.plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(plan), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("TEST_NOT_EXECUTED: p.SlowTest was selected for :integrationTest but did not "
                + "run. The plan names an edit of its sources, which explains a class whose tests run in another test "
                + "task now. But no other task has a result of it."), project.errors);
    }

    /** UpperTest has a test for each task. Then its test of {@code :test} gets the tag of the other task. */
    @Test
    void testThatGetsTheTagOfAnotherTaskTakesTheLastResultOfItsClassWithIt() throws Exception {
        String source = """
                package p;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                class UpperTest {
                    @Test void one() { new Upper().of("x"); }
                    @Test @Tag("slow") void two() { new Upper().of("y"); }
                }
                """;
        recordSplitByTag(source);
        project.repo.write(EngineProject.UPPER_TEST, source.replace("@Test void one()", "@Test @Tag(\"slow\") void one()"));
        project.repo.commit();
        project.graph();
        assertEquals(1, project.launchTagged(false, "test").getTestsSucceededCount());
        assertEquals(3, project.launchTagged(true, "test", "it").getTestsSucceededCount());
        Map<String, Object> plan = project.plan();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(plan), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.reportSecond("SlowTest", "two()");
        project.reportSecond("UpperTest", "one()", "two()");
        project.expect(0, "verify", project.verifyRequest());

        // The test that moved did not run in the other task.
        project.reportSecond("UpperTest", "two()");
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("TEST_NOT_EXECUTED: p.UpperTest was selected for :test but did not run."),
                project.errors);
    }
}
