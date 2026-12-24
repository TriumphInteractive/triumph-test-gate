package com.triumphinteractive.testgate.gradle;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Deletes reports and shards of earlier runs before a recording starts. */
@UntrackedTask(because = "Only deletes files")
public abstract class TestGatePrepareRecording extends ProjectEngineTask {

    @TaskAction
    void prepare() {
        deleteEarlierRun();
    }
}
