package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

/** Hands what the tests of a recording left behind to the engine. */
@DisableCachingByDefault(because = "Depends on the state of the Git repository")
public abstract class RecordedRunTask extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    /** The recording that this build has started. */
    RunState recording() {
        RunState recording = RunState.read(getRunState().get().getAsFile(), getCurrentBuild().get());
        // A disabled or skipped start leaves the shards and the reports of an earlier recording.
        getCurrentBuild().get().requireRun(recording.id(), getName(), "testGatePrepareRecording");
        return recording;
    }

    /** A request for {@code merge} without the outputs. */
    Map<String, Object> request(RunState recording) {
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", allGateFiles());
        request.put("shards", Json.path(getShardsDirectory().get().getAsFile()));
        request.put("junitXml", junitXml());
        request.put("testOwners", testOwners());
        request.put("recordingId", recording.id());
        request.put("executions", executions());
        request.put("testTasks", recording.testTasks());
        request.put("candidates", recording.candidates());
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        return request;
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
