package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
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

    /** Baseline, kill-switch, and audit log. They do not make the working tree dirty. */
    @Internal
    public abstract ConfigurableFileCollection getGateFiles();

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void merge() {
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", paths(getGateFiles()));
        request.put("shards", Json.path(getShardsDirectory().get().getAsFile()));
        request.put("junitXml", junitXml());
        request.put("toolchain", toolchain());
        // The engine writes only after all checks have passed, and the receipt last.
        request.put("outputCoverage", path(getCoverageFile()));
        request.put("outputGraph", path(getGraphFile()));
        request.put("outputReceipt", path(getReceiptFile()));
        runProjectEngine("merge", request);
    }
}
