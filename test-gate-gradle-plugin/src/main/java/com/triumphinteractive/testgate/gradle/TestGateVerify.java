package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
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
    public abstract RegularFileProperty getKillSwitch();

    @Input
    public abstract Property<Boolean> getTripOnMissedFailure();

    @Input
    public abstract SetProperty<String> getInfrastructureFailures();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void verify() {
        RunFiles.delete(getReceiptFile().get().getAsFile());
        Map<String, String> executions = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            executions.put(test.getPath().get(), Json.path(test.getExecutionMarker().get().getAsFile()));
        }
        Map<String, Object> request = new TreeMap<>();
        request.put("selection", path(getSelectionFile()));
        request.put("headGraph", path(getHeadGraph()));
        request.put("baselineCoverage", pathIfPresent(getBaselineCoverage()));
        request.put("junitXml", junitXml());
        request.put("executions", executions);
        request.put("toolchain", toolchain());
        request.put("killSwitch", path(getKillSwitch()));
        request.put("tripOnMissedFailure", getTripOnMissedFailure().get());
        request.put("infrastructureFailures", new ArrayList<>(new TreeSet<>(getInfrastructureFailures().get())));
        request.put("output", path(getReceiptFile()));
        boolean passed = false;
        try {
            runProjectEngine("verify", request);
            passed = true;
        } finally {
            if (!passed) {
                RunFiles.delete(getReceiptFile().get().getAsFile());
            }
        }
    }
}
