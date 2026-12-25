package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.RunState;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Deletes what earlier runs left behind, and notes the setups of the test tasks, before a recording starts. */
@UntrackedTask(because = "Starts a new recording")
public abstract class TestGatePrepareRecording extends ProjectEngineTask {

    @TaskAction
    void prepare() {
        deleteEarlierRun();
        RunState recording = describeRun();
        recording.write(getRunState().get().getAsFile());
        getCurrentBuild().get().runStarted(recording.id());
    }
}
