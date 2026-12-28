package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Creates a new baseline from all parts of a split recording. It runs no test. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateMergeParts extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    /** What {@code testGateListTests} wrote. The engine says what is wrong with it. */
    @Internal
    public abstract RegularFileProperty getTestsFile();

    /** Has one directory for each part, and nothing else. The engine looks at it without following a link. */
    @Internal
    public abstract DirectoryProperty getPartsDirectory();

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void merge() {
        RunState now = describeRun();
        Map<String, String> failWithoutTests = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            if (!test.getFailsWithoutTests().get().isEmpty()) {
                failWithoutTests.put(test.getPath().get(), test.getFailsWithoutTests().get());
            }
        }
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", allGateFiles());
        request.put("tests", path(getTestsFile()));
        request.put("parts", Json.path(getPartsDirectory().get().getAsFile()));
        request.put("testTasks", now.testTasks());
        request.put("candidates", now.candidates());
        request.put("failWithoutTests", failWithoutTests);
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        // The engine replaces them only after all checks have passed.
        request.put("outputCoverage", path(getCoverageFile()));
        request.put("outputGraph", path(getGraphFile()));
        request.put("outputReceipt", path(getReceiptFile()));
        runProjectEngine("merge-parts", request);
    }
}
