package com.triumphinteractive.testgate.gradle;

import java.util.Map;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Writes the dependency graph of the compiled project. */
@UntrackedTask(because = "Adapters may read any file of the project, and a stale graph would hide a change")
public abstract class TestGateGraph extends ProjectEngineTask {

    /** Baseline, kill-switch, and audit log. They do not make the working tree dirty. */
    @Internal
    public abstract ConfigurableFileCollection getGateFiles();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @TaskAction
    void writeGraph() {
        runProjectEngine("graph", Map.of(
                "gateFiles", paths(getGateFiles()),
                "output", path(getGraphFile())));
    }
}
