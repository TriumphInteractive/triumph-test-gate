package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.cli.EngineProject.UPPER_TEST;
import static com.triumphinteractive.testgate.core.cli.RealRun.LOWER_TEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.cli.RealRun.Tasks;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test results when a change to a test source coincides with a change to discovery. */
class ChangedTestDiscoveryTest {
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
    void twoTaskParameterizedMethodDropsSecondTaskWhenTestFileEditedFails() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        String source = """
                package p;
                import org.junit.jupiter.params.ParameterizedTest;
                import org.junit.jupiter.params.provider.ValueSource;
                class UpperTest {
                    @ParameterizedTest @ValueSource(ints = {1, 2}) void charge(int n) { new Upper().of("y"); }
                }
                """;
        run.write(UPPER_TEST, source);
        run.delete("src/test/java/p/AdderTest.java");
        run.project.secondTask = ":integrationTest";
        run.project.splitByTag = false;
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = run.project.launchTask(null, null, "test");
        run.recordResults();
        run.project.expect(0, "merge", run.project.mergeRequest());
        run.project.repo.commit();

        run.project.secondTask = null;
        run.write("build.gradle", "// accidentally dropped :integrationTest\n");
        run.write(UPPER_TEST, source.replace("new Upper().of(\"y\")", "new Upper().of(\"edited\")"));
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = null;
        Map<String, Object> plan = run.project.plan();
        assertEquals("FULL", plan.get("decision"));
        run.writeResults();

        run.fails("FEWER_TESTS: p.UpperTest ran 'charge(int)' 2 times in the other tasks, and 4 times in the baseline.");
    }

    @Test
    void modifiedTestFileStillOnDiskDroppedByRemovedTaskFails() throws Exception {
        RealRun run = realRun(Tasks.SOURCE_SETS);
        String itSource = RealRun.testClass("ItTest", null, RealRun.test("integration"));
        String itPath = EngineProject.SECOND_SOURCES + "/p/ItTest.java";
        run.write(itPath, itSource);
        run.record();

        run.write(itPath, itSource.replace("\"x\"", "\"updated\""));
        run.project.secondTask = null;
        run.write("build.gradle", "// accidentally removed :integrationTest\n");
        run.project.repo.commit();
        run.project.graph();
        run.first = run.project.launchTask(null, null, "test");
        run.second = null;
        Map<String, Object> plan = run.project.plan();
        assertEquals("FULL", plan.get("decision"));
        run.writeResults();

        run.fails("FEWER_TESTS: p.ItTest");
    }

    @Test
    void removingTestAnnotationFromOnlyTestWithAppendOnlyOffFails() throws Exception {
        RealRun run = realRun(Tasks.ONE);
        run.project.policy.put("enforceAppendOnlyTestEdits", false);
        run.write(UPPER_TEST, RealRun.testClass("UpperTest", null, RealRun.test("one")));
        run.record();

        run.write(UPPER_TEST, "package p;\nclass UpperTest {\n    void one() { new Upper().of(\"x\"); }\n}\n");
        Map<String, Object> plan = run.commitPlanAndRun();
        assertEquals("SCOPED", plan.get("decision"));

        run.fails("FEWER_TESTS: p.UpperTest");
    }
}
