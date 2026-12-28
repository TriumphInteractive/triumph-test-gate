package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Turns the shards of a recording run into a new baseline. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateMergeCoverage extends RecordedRunTask {

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void merge() {
        RunState recording = recording();
        if (recording.part() != null) {
            throw new GradleException(getName() + " needs a complete recording, and this build recorded a part of one. "
                    + "Use testGateRecordPart for a part.");
        }
        Map<String, Object> request = request(recording);
        // The engine replaces them only after all checks have passed.
        request.put("outputCoverage", path(getCoverageFile()));
        request.put("outputGraph", path(getGraphFile()));
        request.put("outputReceipt", path(getReceiptFile()));
        runProjectEngine("merge", request);
    }
}
