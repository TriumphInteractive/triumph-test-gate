package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import java.io.File;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Checks that exactly the planned tests ran and passed, and writes the receipt. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateVerify extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getSelectionFile();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @Internal
    public abstract RegularFileProperty getBaselineCoverage();

    @Internal
    public abstract RegularFileProperty getBaselineGraph();

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    @Input
    public abstract Property<Boolean> getTripOnMissedFailure();

    @Input
    public abstract SetProperty<String> getInfrastructureFailures();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void verify() {
        getCurrentBuild().get().verdictStarted();
        // After this, the end of a task cannot remove the new receipt any more.
        getCurrentBuild().get().removeEarlierReceipt();
        RunFiles.delete(getReceiptFile().get().getAsFile());
        // A disabled or skipped testGatePlan leaves the plan of an earlier build, and its tests with it.
        getCurrentBuild().get().requireRun(
                PlannedTests.planId(getSelectionFile().get().getAsFile()), getName(), "testGatePlan");
        // Also of a task without selected tests: the plan was made before the task had its turn.
        getCurrentBuild().get().requireSetupsCompared(getName(), executions().keySet());
        Map<String, Object> request = new TreeMap<>();
        request.put("selection", path(getSelectionFile()));
        request.put("headGraph", path(getHeadGraph()));
        request.put("baselineGraph", pathIfPresent(getBaselineGraph()));
        request.put("baselineCoverage", pathIfPresent(getBaselineCoverage()));
        request.put("junitXml", junitXml());
        request.put("testOwners", testOwners());
        request.put("executions", executions());
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        request.put("killSwitch", path(getKillSwitch()));
        request.put("auditLog", path(getAuditLog()));
        request.put("otherGateFiles", otherGateFiles());
        request.put("tripOnMissedFailure", getTripOnMissedFailure().get());
        request.put("infrastructureFailures", new ArrayList<>(new TreeSet<>(getInfrastructureFailures().get())));
        request.put("output", path(getReceiptFile()));
        // The engine also writes a receipt when the gate fails, unless the results have no owners (TEST_OWNERS).
        runProjectEngine("verify", request);
    }

    @Override
    String failureHint(String reasons) {
        File receipt = getReceiptFile().get().getAsFile();
        return (receipt.exists() ? "\nThe receipt has the details: " + receipt : "")
                + "\nWhy a test was selected: testGateExplain --file <changed file> --test <test class>";
    }
}
