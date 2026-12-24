package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Turns the shards of a recording run into a new baseline. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateMergeCoverage extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void merge() {
        RunState recording = RunState.read(getRunState().get().getAsFile());
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", allGateFiles());
        request.put("shards", Json.path(getShardsDirectory().get().getAsFile()));
        request.put("junitXml", junitXml());
        request.put("recordingId", recording.id());
        request.put("executions", executions());
        request.put("testTasks", recording.testTasks());
        request.put("toolchain", toolchain());
        // The engine replaces them only after all checks have passed.
        request.put("outputCoverage", path(getCoverageFile()));
        request.put("outputGraph", path(getGraphFile()));
        request.put("outputReceipt", path(getReceiptFile()));
        runProjectEngine("merge", request);
    }
}
