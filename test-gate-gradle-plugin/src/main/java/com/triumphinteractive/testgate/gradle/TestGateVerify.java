package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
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

    private static final String FAILED = "TEST_FAILED: ";
    private static final String MISSED = "MISSED_FAILURE: ";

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
        getCurrentBuild().get().requireRun(PlannedTests.planId(getSelectionFile().get().getAsFile(),
                getCurrentBuild().get()), getName(), "testGatePlan");
        // Also of a task without selected tests: the plan was made before the task had its turn.
        getCurrentBuild().get().requireSetupsCompared(getName(), executions().keySet(), "the plan");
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
        File killSwitch = getKillSwitch().get().getAsFile();
        List<String> lines = reasons.lines().toList();
        StringBuilder hint = new StringBuilder();
        if (receipt.exists()) {
            hint.append("\nThe receipt has the details: ").append(receipt);
        }
        if (killSwitch.exists() && lines.stream().anyMatch(line -> line.startsWith(MISSED))) {
            hint.append("\nThe kill-switch is active, so every run is a full run: ").append(killSwitch)
                    .append("\nWhen the cause is fixed: testGateClearKillSwitch --reason \"<cause and fix>\"");
        }
        if (lines.stream().anyMatch(line -> isAboutASelectedTest(line, lines))) {
            hint.append("\nWhy a test was selected: testGateExplain --file <changed file> --test <test class>");
        }
        return hint.toString();
    }

    /** Whether the reason for the selection of a test can help here: a chosen test failed, or has no result. */
    private static boolean isAboutASelectedTest(String line, List<String> lines) {
        if (line.startsWith("TEST_NOT_EXECUTED: ")) {
            return true;
        }
        if (!line.startsWith(FAILED)) {
            return false;
        }
        // The same failure is there a second time if the selector would have left the test out.
        String failure = line.substring(FAILED.length(), line.length() - 1);
        return lines.stream().noneMatch(other -> other.startsWith(MISSED + failure + ", "));
    }
}
