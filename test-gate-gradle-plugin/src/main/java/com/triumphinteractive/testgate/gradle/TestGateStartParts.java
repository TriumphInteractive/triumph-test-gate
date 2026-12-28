package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import java.io.File;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Starts a gate run whose tests run in several builds. {@code testGatePlan} has written the plan into the directory of
 * the run by now. This task says how to go on.
 */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateStartParts extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getSelectionFile();

    @Internal
    public abstract DirectoryProperty getRunDirectory();

    @TaskAction
    void start() {
        String id = PlannedTests.planId(getSelectionFile().get().getAsFile(), getCurrentBuild().get());
        getCurrentBuild().get().requireRun(id, getName(), "testGatePlan");
        File directory = getRunDirectory().get().getAsFile();
        if (!new File(directory, "plan.json").isFile()) {
            getLogger().lifecycle("The plan selects no test, so there is nothing to run in parts, and {} has no plan. "
                    + "Run testGateVerify in one build: it checks the test tasks and writes the receipt.", directory);
            return;
        }
        getLogger().lifecycle("The run in parts {} starts. The plan is {}.\n"
                + "Each part: testGateRunPart -PtestGateRun=<directory> -PtestGatePart=<file>, and the file has "
                + "\"recordingId\": \"{}\".\n"
                + "At the end: testGateVerifyParts -PtestGateRun=<directory> -PtestGateRunId={}\n"
                + "Keep the id apart from the directory. It shows the last step that the directory is the one of this "
                + "run.", id, new File(directory, "plan.json"), id, id);
    }
}
