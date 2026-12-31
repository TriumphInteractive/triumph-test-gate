package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import java.util.Map;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Checks that exactly the planned tests ran and passed, and writes the receipt. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateVerify extends VerdictTask {

    @TaskAction
    void verify() {
        getCurrentBuild().get().verdictStarted();
        // After this, the end of a task cannot remove the new receipt any more.
        getCurrentBuild().get().removeEarlierResult();
        RunFiles.delete(getReceiptFile().get().getAsFile());
        RunFiles.delete(getSummaryFile().get().getAsFile());
        // A disabled or skipped testGatePlan leaves the plan of an earlier build, and its tests with it.
        getCurrentBuild().get().requireRun(PlannedTests.planId(getSelectionFile().get().getAsFile(),
                getCurrentBuild().get()), getName(), "testGatePlan");
        // Also of a task without selected tests: the plan was made before the task had its turn.
        getCurrentBuild().get().requireSetupsCompared(getName(), executions().keySet(), "the plan");
        Map<String, Object> request = request();
        request.put("junitXml", junitXml());
        request.put("testOwners", testOwners());
        request.put("executions", executions());
        // The engine also writes a receipt when the gate fails, unless the results have no owners (TEST_OWNERS).
        runProjectEngine("verify", request);
    }
}
