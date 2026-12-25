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
        // A disabled or skipped start leaves the shards and the reports of an earlier recording.
        getCurrentBuild().get().requireRun(recording.id(), getName(), "testGatePrepareRecording");
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", allGateFiles());
        request.put("shards", Json.path(getShardsDirectory().get().getAsFile()));
        request.put("junitXml", junitXml());
        request.put("testOwners", testOwners());
        request.put("recordingId", recording.id());
        request.put("executions", executions());
        request.put("testTasks", recording.testTasks());
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        // The engine replaces them only after all checks have passed.
        request.put("outputCoverage", path(getCoverageFile()));
        request.put("outputGraph", path(getGraphFile()));
        request.put("outputReceipt", path(getReceiptFile()));
        runProjectEngine("merge", request);
    }

    @Override
    String failureHint(String reasons) {
        // The recorder reports this for classes that ran at the same time in one JVM.
        if (!reasons.contains("overlapped")) {
            return "";
        }
        return "\nTest classes ran at the same time in one JVM, and the recorder cannot tell them apart. A "
                + "recording turns that off for JUnit Jupiter. For another test engine turn it off yourself, "
                + "only while recording: test JVMs of a recording have the system property "
                + "testgate.record=true. In SpockConfig.groovy for example: runner { parallel { enabled("
                + "!Boolean.getBoolean('testgate.record')) } }";
    }
}
