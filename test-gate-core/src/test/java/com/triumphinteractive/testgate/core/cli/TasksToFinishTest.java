package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which test tasks must leave their marker in a run in one build. The plan says it, and the verdict goes by it. */
class TasksToFinishTest {

    private static final String UNFINISHED = "TASK_NOT_EXECUTED: :it did not run, or did not finish.";
    private static final String SCRIPT = "build/classes/it/p/Script.class";

    @TempDir
    Path temp;

    private EngineProject project;

    @BeforeEach
    void createProject() throws Exception {
        project = new EngineProject(temp.toRealPath());
        project.secondTask = ":it";
    }

    /** The second task has a class, and the graph knows no test in it. */
    private void withScript() throws Exception {
        project.repo.write(EngineProject.SECOND_SOURCES + "/p/Script.java", "package p;\nclass Script { }\n");
        baseline();
    }

    /** The classes of the second task are what the project has at {@link EngineProject#SECOND_SOURCES}. */
    private void baseline() throws Exception {
        record(List.of(ran("AdderTest"), ran("UpperTest")), List.of());
    }

    private static EngineProject.Ran ran(String test) {
        return new EngineProject.Ran(List.of("p." + test), "one()", null, false, false);
    }

    private void record(List<EngineProject.Ran> first, List<EngineProject.Ran> second) throws Exception {
        project.repo.write(".gitignore", "build/\n");
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        project.repo.write("src/test/java/p/AdderTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);"));
        project.repo.write(EngineProject.UPPER_TEST, EngineProject.test("Upper", "one", "new Upper().of(\"x\");"));
        project.repo.commit();
        project.graph();
        project.shards(first, second);
        Files.createDirectories(project.root.resolve("build/itresults"));
        for (EngineProject.Ran one : first) {
            project.report(one.runner().substring(2), one.method());
        }
        for (EngineProject.Ran one : second) {
            project.reportSecond(one.runner().substring(2), one.method());
        }
        project.expect(0, "merge", project.mergeRequest());
    }

    /** Plans a full run, in which the first task passes and the second one leaves nothing. */
    private Map<String, Object> fullRun() throws Exception {
        Map<String, Object> request = project.planRequest();
        request.put("forceFull", true);
        project.expect(0, "plan", request);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        Files.delete(marker());
        return project.json("build/selection.json");
    }

    private Path marker() {
        return project.root.resolve("build/itmarker");
    }

    private void finish() throws Exception {
        project.repo.write("build/itmarker", project.json("build/selection.json").get("planId") + "\n");
    }

    private void refused(String problem) throws Exception {
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains(problem), project.errors);
        assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
    }

    private void passed() throws Exception {
        project.expect(0, "verify", project.verifyRequest());
        assertEquals("PASSED", project.json("build/receipt.json").get("outcome"));
    }

    /** Only a task that finished shows that no other test engine finds a test in its classes. */
    @Test
    void aFullRunNeedsTheMarkerOfATaskWithoutAKnownTest() throws Exception {
        withScript();
        Map<String, Object> plan = fullRun();
        assertEquals(List.of(), CanonicalJson.object(plan.get("selectedTests"), "selectedTests").get(":it"));
        assertEquals(List.of(":it", ":test"), plan.get("tasksToFinish"));
        refused(UNFINISHED);
        finish();
        passed();
    }

    @Test
    void whatChangesAfterThePlanDoesNotHideTheTask() throws Exception {
        withScript();
        fullRun();
        Files.delete(project.root.resolve(SCRIPT));
        project.excluded.add("p.Script");
        refused(UNFINISHED);
    }

    @Test
    void aTaskWithoutAClassFileHasNothingToFinish() throws Exception {
        baseline();
        assertEquals(List.of(":test"), fullRun().get("tasksToFinish"));
        passed();
    }

    @Test
    void aScopedRunNeedsNoMarkerOfATaskWithoutSelectedTests() throws Exception {
        withScript();
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.graph();
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"));
        assertEquals(List.of(":test"), plan.get("tasksToFinish"));
        project.clearResults();
        project.report("AdderTest", "one()");
        Files.delete(marker());
        passed();
    }

    /** Without the member, a plan would read as one that needs no marker. */
    @Test
    void aPlanWithoutTheTasksIsRefused() throws Exception {
        withScript();
        fullRun();
        finish();
        rewrite(plan -> {
            plan.put("schemaVersion", 1);
            plan.remove("tasksToFinish");
            plan.remove("notLookedAt");
        });
        project.expect(3, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("Unsupported schemaVersion 1"), project.errors);
        assertFalse(Files.exists(project.root.resolve("build/receipt.json")));
        rewrite(plan -> plan.put("schemaVersion", 3));
        project.expect(3, "verify", project.verifyRequest());
        assertTrue(project.errors.contains("tasksToFinish"), project.errors);
        assertFalse(Files.exists(project.root.resolve("build/receipt.json")));
    }

    private void rewrite(Consumer<Map<String, Object>> edit) throws Exception {
        Map<String, Object> plan = new TreeMap<>(project.json("build/selection.json"));
        plan.remove("selectionSha256");
        edit.accept(plan);
        plan.put("selectionSha256", Digests.sha256(CanonicalJson.write(plan)));
        CanonicalJson.writeFile(project.root.resolve("build/selection.json"), plan);
    }

    /** Both tasks have the new class in their class directories, and a pattern of the second one leaves it out. */
    private Map<String, Object> newTestOnlyInTheFirst(String body) throws Exception {
        project.splitByTag = true;
        List<EngineProject.Ran> both = List.of(ran("AdderTest"), ran("UpperTest"));
        record(both, both);
        project.repo.write("src/test/java/p/NewTest.java", body);
        project.graph();
        project.excludedFromSecond.add("p.NewTest");
        Map<String, Object> plan = project.plan();
        assertEquals("SCOPED", plan.get("decision"), plan.toString());
        assertEquals(Map.of(":test", List.of("p.NewTest"), ":it", List.of("p.NewTest")), plan.get("selectedTests"));
        project.clearResults();
        project.report("NewTest", "one()");
        Files.delete(marker());
        return plan;
    }

    @Test
    void aTaskWhosePatternsLeaveOutAllOfItsTestsHasNothingToFinish() throws Exception {
        Map<String, Object> plan = newTestOnlyInTheFirst(EngineProject.test("New", "one", "new Adder().add(1, 2);"));
        assertEquals(List.of(":test"), plan.get("tasksToFinish"));
        assertEquals(Map.of(":it", List.of("p.NewTest")), plan.get("notLookedAt"));
        passed();

        // The class still has to run somewhere.
        project.clearResults();
        Files.delete(marker());
        refused("TEST_NOT_EXECUTED: p.NewTest was selected for :it but did not run.");
    }

    /** Gradle gives the task the nested class, which can have tests of its own. */
    @Test
    void aNestedClassThatThePatternsLeaveInMustFinish() throws Exception {
        Map<String, Object> plan = newTestOnlyInTheFirst(EngineProject.test("New", "one", "new Adder().add(1, 2);")
                .replaceFirst("\\}\\s*$", "static class Data { }\n}\n"));
        assertEquals(List.of(":it", ":test"), plan.get("tasksToFinish"));
        assertEquals(Map.of(), plan.get("notLookedAt"));
        refused(UNFINISHED);
        finish();
        passed();
    }

    /** A pattern is no way around a test that the task ran for the baseline. */
    @Test
    void aTestOfTheBaselineIsOwedAlsoIfAPatternLeavesItOut() throws Exception {
        newTestOnlyInTheFirst(EngineProject.test("New", "one", "new Adder().add(1, 2);"));
        project.excludedFromSecond.addAll(List.of("p.AdderTest", "p.UpperTest"));
        Map<String, Object> plan = project.plan();
        assertEquals("FULL", plan.get("decision"));
        assertEquals(List.of(":test"), plan.get("tasksToFinish"));
        project.clearResults();
        for (String test : List.of("AdderTest", "UpperTest", "NewTest")) {
            project.report(test, "one()");
        }
        Files.delete(marker());
        refused("TEST_NOT_EXECUTED: p.AdderTest was selected for :it but did not run.");
    }
}
