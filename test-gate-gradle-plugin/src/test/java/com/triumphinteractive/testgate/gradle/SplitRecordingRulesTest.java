package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.BuildTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Command lines that mix a split recording with something else, or that leave out what it needs. */
class SplitRecordingRulesTest {

    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String PART = "-PtestGatePart=part.json";
    private static final List<String> MERGE_PARTS = List.of("testGateMergeParts", "-PtestGateTests=tests.json",
            "-PtestGateParts=parts");

    @TempDir
    Path directory;

    private static void refused(TestProject project, String message, List<String> first, String... more) {
        List<String> arguments = new ArrayList<>(first);
        arguments.addAll(List.of(more));
        BuildResult result = project.fail(arguments.toArray(String[]::new));
        assertTrue(TestProject.failure(result).contains(message), arguments + "\n" + result.getOutput());
        // Of each project of the build.
        for (BuildTask task : result.getTasks()) {
            assertFalse(Set.of("test", "testGatePlan", "testGatePrepareRecording").contains(
                    task.getPath().substring(task.getPath().lastIndexOf(':') + 1)), arguments + " ran " + task);
        }
    }

    /** The projects a and b, each with a gate of its own. */
    static TestProject twoProjects(Path directory) {
        TestProject project = new TestProject(directory);
        project.write("settings.gradle", "rootProject.name = 'sample'\ninclude 'a', 'b'\n");
        for (String name : List.of("a", "b")) {
            project.write(name + "/build.gradle", """
                    plugins {
                        id 'java-library'
                        id 'com.triumphinteractive.test-gate'
                    }
                    repositories { maven { url = uri("${rootDir}/stub/repo") } }
                    """ + TestProject.JUNIT);
        }
        return project;
    }

    @Test
    void theKindsOfRunExcludeEachOther() {
        TestProject project = TestProject.java(directory, "");
        String own = " do not work in one build: each of them is a run of its own.";
        String complete = "testGateVerify and -PtestGateCollect=true do not work in one build";
        refused(project, complete, List.of("testGateVerify", "testGateMergeCoverage", COLLECT));
        refused(project, complete, List.of("testGateVerify", "testGateRecordPart", COLLECT, PART));
        refused(project, "testGateVerify and testGateRecordPart" + own, List.of("testGateVerify", "testGateRecordPart",
                PART));
        refused(project, "testGateVerify and testGateMergeParts" + own, MERGE_PARTS, "testGateVerify");
        refused(project, "testGateMergeCoverage and testGateRecordPart" + own, List.of("testGateMergeCoverage",
                "testGateRecordPart", COLLECT, PART));
        refused(project, "testGateMergeCoverage and testGateMergeParts" + own, MERGE_PARTS, "testGateMergeCoverage",
                COLLECT);
        refused(project, "testGateRecordPart and testGateMergeParts" + own, MERGE_PARTS, "testGateRecordPart", COLLECT,
                PART);
        refused(project, "testGateMergeParts and -PtestGateCollect=true do not work in one build", MERGE_PARTS, "test",
                COLLECT);
    }

    @Test
    void whatAStepNeedsIsNamed() {
        TestProject project = TestProject.java(directory, "");
        String part = "testGateRecordPart needs -PtestGateCollect=true and -PtestGatePart=<file>";
        refused(project, part, List.of("testGateRecordPart"));
        refused(project, part, List.of("testGateRecordPart", COLLECT));
        refused(project, part, List.of("testGateRecordPart", PART));
        String merge = "testGateMergeParts needs -PtestGateTests=<tests.json> and -PtestGateParts=<directory";
        refused(project, merge, List.of("testGateMergeParts"));
        refused(project, merge, List.of("testGateMergeParts", "-PtestGateTests=tests.json"));
        refused(project, merge, List.of("testGateMergeParts", "-PtestGateParts=parts"));
        String only = "-PtestGatePart works only with testGateRecordPart or testGateRunPart.";
        refused(project, only, List.of("test", PART));
        refused(project, only, List.of("test", COLLECT, PART));
        refused(project, only, List.of("testGateMergeCoverage", COLLECT, PART));
        refused(project, only, List.of("testGateVerify", PART));
        refused(project, only, List.of("testGateListTests", PART));
        refused(project, only, MERGE_PARTS, PART);
        for (String task : List.of("testGateListTests", "testGateRecordPart", "testGateMergeParts")) {
            List<String> arguments = new ArrayList<>(List.of(task, "-x", "testGateGraph"));
            if (task.equals("testGateRecordPart")) {
                arguments.addAll(List.of(COLLECT, PART));
            } else if (task.equals("testGateMergeParts")) {
                arguments.addAll(MERGE_PARTS);
            }
            refused(project, "The test gate needs :testGateGraph, which -x excludes.", arguments);
        }
        refused(project, "The test gate needs :test, which -x excludes.",
                List.of("testGateRecordPart", COLLECT, PART, "-x", "test"));
    }

    /** One property for the whole build: a project that records nothing of it would run all of its tests. */
    @Test
    void aPartOfOneProjectSaysNothingAboutTheTestsOfAnother() {
        TestProject project = twoProjects(directory);
        refused(project, "-PtestGatePart works only with testGateRecordPart or testGateRunPart.",
                List.of(":a:testGateRecordPart", ":b:test", COLLECT, PART));
        // The other project does nothing here, so the build comes as far as the file, which is not there.
        BuildResult alone = project.fail(":a:testGateRecordPart", COLLECT, PART);
        assertFalse(alone.getOutput().contains("works only with"), alone.getOutput());
        assertTrue(alone.task(":a:testGatePrepareRecording") != null, alone.getOutput());
    }

    /**
     * Only testGateVerify and testGateMergeParts work together in two projects, see RealEngineSplitRecordingTest: the
     * properties of all other pairs count for the whole build.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Verify        | MergeCoverage | testGateVerify and -PtestGateCollect=true do not work in one build
            Verify        | RecordPart    | testGateVerify and -PtestGateCollect=true do not work in one build
            MergeCoverage | RecordPart    | -PtestGatePart works only with testGateRecordPart or testGateRunPart.
            MergeCoverage | MergeParts    | testGateMergeParts and -PtestGateCollect=true do not work in one build
            RecordPart    | MergeParts    | -PtestGatePart works only with testGateRecordPart or testGateRunPart.
            """)
    void theOtherKindsOfRunExcludeEachOtherAcrossProjectsToo(String first, String second, String message) {
        TestProject project = twoProjects(directory);
        for (String order : List.of(":a:testGate%s,:b:testGate%s", ":b:testGate%s,:a:testGate%s")) {
            List<String> arguments = new ArrayList<>(List.of(order.formatted(first, second).split(",")));
            arguments.add(COLLECT);
            if (second.equals("RecordPart") || first.equals("RecordPart")) {
                arguments.add(PART);
            }
            if (second.equals("MergeParts")) {
                arguments.addAll(MERGE_PARTS.subList(1, MERGE_PARTS.size()));
            }
            refused(project, message, arguments);
        }
    }

    /** What the preparation of a recording wrote says what is recorded, and nothing else may change it. */
    @Test
    void aCompleteRecordingRefusesTheStateOfAPart() {
        TestProject project = TestProject.java(directory, """
                def state = layout.buildDirectory.file('test-gate/run.json')
                testGatePrepareRecording.doLast {
                    def file = state.get().asFile
                    file.text = file.text.replaceFirst('[{]', '{"part": {},')
                }
                """);
        String failure = TestProject.failure(project.fail("testGateMergeCoverage", COLLECT));
        assertTrue(failure.contains("run.json changed while the build ran"), failure);
        assertFalse(project.exists(".test-gate/baseline/receipt.json"));
    }
}
