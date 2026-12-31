package com.triumphinteractive.testgate.gradle;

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
import org.gradle.work.DisableCachingByDefault;

/** Compares what ran with the plan, and writes the receipt of the run. */
@DisableCachingByDefault(because = "Depends on the state of the Git repository")
public abstract class VerdictTask extends ProjectEngineTask {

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

    @OutputFile
    public abstract RegularFileProperty getSummaryFile();

    /** What a request has whatever the results come from. */
    Map<String, Object> request() {
        Map<String, Object> request = new TreeMap<>();
        request.put("selection", path(getSelectionFile()));
        request.put("headGraph", path(getHeadGraph()));
        request.put("baselineGraph", pathIfPresent(getBaselineGraph()));
        request.put("baselineCoverage", pathIfPresent(getBaselineCoverage()));
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        request.put("killSwitch", path(getKillSwitch()));
        request.put("auditLog", path(getAuditLog()));
        request.put("otherGateFiles", otherGateFiles());
        request.put("tripOnMissedFailure", getTripOnMissedFailure().get());
        request.put("infrastructureFailures", new ArrayList<>(new TreeSet<>(getInfrastructureFailures().get())));
        request.put("output", path(getReceiptFile()));
        request.put("summary", path(getSummaryFile()));
        request.put("appendStepSummary", true);
        return request;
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
