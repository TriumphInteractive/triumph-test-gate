package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.io.File;
import java.util.Map;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Deletes what earlier runs left behind, and notes the setups of the test tasks, before a recording starts. */
@UntrackedTask(because = "Starts a new recording")
public abstract class TestGatePrepareRecording extends ProjectEngineTask {

    @Internal
    public abstract RegularFileProperty getHeadGraph();

    /** What this build has of a split recording. Absent for a complete recording. */
    @Internal
    public abstract RegularFileProperty getPartFile();

    /** The result of an earlier part. */
    @Internal
    public abstract ConfigurableFileCollection getEarlierPart();

    @TaskAction
    void prepare() {
        deleteEarlierRun();
        if (getPartFile().isPresent()) {
            getEarlierPart().forEach(RunFiles::delete);
        }
        RunState recording = describeRun();
        if (getPartFile().isPresent()) {
            recording = recording.withPart(readPart(recording));
        }
        recording.write(getRunState().get().getAsFile(), getCurrentBuild().get());
        getCurrentBuild().get().runStarted(recording.id());
    }

    /**
     * The only moment at which the part file is read. Everything later uses the state of the run, so that the tests that
     * run and the tests that the result names are the same, whatever happens to the file.
     */
    private Map<?, ?> readPart(RunState recording) {
        File output = new File(getTemporaryDir(), "part.json");
        runProjectEngine("start-part", Map.of(
                "headGraph", path(getHeadGraph()),
                "gateFiles", allGateFiles(),
                "testTasks", recording.testTasks(),
                "part", path(getPartFile()),
                "output", Json.path(output)));
        return Json.read(output);
    }
}
