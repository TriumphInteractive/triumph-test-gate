package com.triumphinteractive.testgate.gradle;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Deletes what earlier runs left behind, and notes the setups of the test tasks, before a recording starts. */
@UntrackedTask(because = "Starts a new recording")
public abstract class TestGatePrepareRecording extends ProjectEngineTask {

    @TaskAction
    void prepare() {
        deleteEarlierRun();
        describeRun().write(getRunState().get().getAsFile());
    }
}
