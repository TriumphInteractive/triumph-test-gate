package com.triumphinteractive.testgate.gradle;

import static org.gradle.testkit.runner.TaskOutcome.FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Command lines that mix a gate run in parts with something else, or that leave out what it needs. */
class GatePartsRulesTest {

    private static final String COLLECT = "-PtestGateCollect=true";
    private static final String RUN = "-PtestGateRun=run";
    private static final String PART = "-PtestGatePart=part.json";
    private static final String ID = "-PtestGateRunId=1";
    /** Each step with everything that it needs. */
    private static final Map<String, List<String>> STEPS = Map.of("testGateStartParts", List.of(RUN),
            "testGateRunPart", List.of(RUN, PART), "testGateVerifyParts", List.of(RUN, ID));

    @TempDir
    Path directory;

    /** The build fails with the message, and before any task. */
    private static void refused(TestProject project, String message, List<String> first, String... more) {
        List<String> arguments = new ArrayList<>(first);
        arguments.addAll(List.of(more));
        BuildResult result = project.fail(arguments.toArray(String[]::new));
        assertTrue(TestProject.failure(result).contains(message), arguments + "\n" + result.getOutput());
        assertEquals(List.of(), result.getTasks(), arguments.toString());
    }

    @Test
    void eachStepIsARunOfItsOwn() {
        TestProject project = TestProject.java(directory, "");
        List<String> all = List.of(RUN, PART, ID);
        String own = " do not work in one build: each of them is a run of its own.";
        for (String other : List.of("testGateStartParts", "testGateRunPart", "testGateVerifyParts")) {
            refused(project, "testGateVerify and " + other + own, all, other, "testGateVerify");
            refused(project, "testGateMergeParts and " + other + own, all, other, "testGateMergeParts",
                    "-PtestGateTests=tests.json", "-PtestGateParts=parts");
            refused(project, other + " and -PtestGateCollect=true do not work in one build", STEPS.get(other), other,
                    COLLECT);
        }
        refused(project, "testGateStartParts and testGateRunPart" + own, all, "testGateStartParts", "testGateRunPart");
        refused(project, "testGateStartParts and testGateVerifyParts" + own, all, "testGateStartParts",
                "testGateVerifyParts");
        refused(project, "testGateRunPart and testGateVerifyParts" + own, all, "testGateRunPart",
                "testGateVerifyParts");
    }

    @Test
    void whatAStepNeedsIsNamed() {
        TestProject project = TestProject.java(directory, "");
        String run = " needs -PtestGateRun (";
        refused(project, "testGateStartParts" + run, List.of("testGateStartParts"));
        refused(project, "testGateRunPart" + run, List.of("testGateRunPart", PART));
        refused(project, "testGateRunPart needs -PtestGatePart (", List.of("testGateRunPart", RUN));
        refused(project, "testGateVerifyParts" + run, List.of("testGateVerifyParts", ID));
        refused(project, "testGateVerifyParts needs -PtestGateRunId (the id that testGateStartParts printed).",
                List.of("testGateVerifyParts", RUN));
        STEPS.forEach((step, needed) -> refused(project, "The test gate needs :testGateGraph, which -x excludes.",
                Stream.concat(Stream.of(step, "-x", "testGateGraph"), needed.stream()).toList()));
        refused(project, "The test gate needs :test, which -x excludes.",
                List.of("testGateRunPart", RUN, PART, "-x", "test"));
        refused(project, "The test gate needs :testGatePlan, which -x excludes.",
                List.of("testGateVerifyParts", RUN, ID, "-x", "testGatePlan"));
    }

    /**
     * A receipt that a build script puts next to the one of testGateVerify. The compiler fails, so no task of the gate
     * comes to delete it, and a build from the configuration cache does not come to the plugin either.
     */
    @Test
    void aSeparateReceiptOfAnEarlierVerdictIsRemovedAtOnce() {
        TestProject project = TestProject.java(directory, """
                testGateVerifyParts { receiptFile = layout.buildDirectory.file('parts/receipt.json') }
                """);
        project.write("src/main/java/demo/Broken.java", "no Java");
        STEPS.forEach((step, needed) -> {
            for (boolean stored : List.of(false, true)) {
                project.write("build/parts/receipt.json", "{}");
                project.write("build/test-gate/receipt.json", "{}");
                BuildResult result = project.fail(Stream.concat(Stream.of(step), needed.stream())
                        .toArray(String[]::new));
                assertEquals(stored, result.getOutput().contains("Reusing configuration cache."), result.getOutput());
                assertEquals(FAILED, result.task(":compileJava").getOutcome());
                assertFalse(project.exists("build/parts/receipt.json"), step);
                assertFalse(project.exists("build/test-gate/receipt.json"), step);
            }
        });
        // A run in one build has nothing to do with it.
        project.write("build/parts/receipt.json", "{}");
        project.fail("testGateVerify");
        assertTrue(project.exists("build/parts/receipt.json"));
    }

    /** Without this the build would run all tests, or give a verdict on something else than its author thinks. */
    @Test
    void aPropertyWithoutItsTaskIsRefused() {
        TestProject project = TestProject.java(directory, "");
        String run = "-PtestGateRun works only with testGateStartParts or testGateRunPart or testGateVerifyParts.";
        for (String task : List.of("test", "testGateVerify", "testGatePlan", "testGateListTests")) {
            refused(project, run, List.of(task, RUN));
        }
        refused(project, "-PtestGatePart works only with", List.of("testGateStartParts", RUN, PART));
        refused(project, "-PtestGatePart works only with", List.of("testGateVerifyParts", RUN, ID, PART));
        refused(project, "-PtestGateRunId works only with testGateVerifyParts.",
                List.of("testGateRunPart", RUN, PART, ID));
        refused(project, "-PtestGateUnfinished works only with testGateVerifyParts.",
                List.of("testGateRunPart", RUN, PART, "-PtestGateUnfinished=x"));
    }

    @Test
    void thePropertiesOfOneProjectSayNothingAboutAnother() {
        TestProject project = SplitRecordingRulesTest.twoProjects(directory);
        refused(project, "-PtestGatePart works only with", List.of(":a:testGateRunPart", ":b:test", RUN, PART));
        refused(project, "-PtestGateRun works only with",
                List.of(":a:testGateVerifyParts", ":b:testGateVerify", RUN, ID));
        // The other project does nothing here, so the build comes as far as the part file, which is not there.
        BuildResult alone = project.fail(":a:testGateRunPart", RUN, PART);
        assertFalse(alone.getOutput().contains("works only with"), alone.getOutput());
        assertNotNull(alone.task(":a:testGatePreparePart"), alone.getOutput());
    }
}
