package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Checks the recording of one part of a split recording, completely and where it ran, and writes the two files that
 * {@code testGateMergeParts} needs of it. They are no baseline.
 */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateRecordPart extends RecordedRunTask {

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    /** The receipt of the part, {@code part.json}. Written last. */
    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void record() {
        RunState recording = recording();
        if (recording.part() == null) {
            throw new GradleException(getName() + " needs the recording of a part, and this build started a complete "
                    + "one.");
        }
        // Also a task that the part gives nothing: only then is it known that its setup is the one that is noted.
        getCurrentBuild().get().requireSetupsCompared(getName(), recording.testTasks().keySet(), "the recording");
        Map<String, Object> request = request(recording);
        Map<String, Object> part = new TreeMap<>(recording.partRequest());
        part.put("output", path(getReceiptFile()));
        request.put("part", part);
        request.put("candidates", recording.candidates());
        request.put("outputCoverage", path(getCoverageFile()));
        runProjectEngine("merge", request);
        getLogger().lifecycle("The files of this part are in {}", getReceiptFile().get().getAsFile().getParent());
    }
}
