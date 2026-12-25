package com.triumphinteractive.testgate.gradle;

import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Writes the dependency graph of the compiled project. */
@UntrackedTask(because = "Adapters may read any file of the project, and a stale graph would hide a change")
public abstract class TestGateGraph extends ProjectEngineTask {

    /** Tasks that write the classes and resources of the project. */
    @Input
    public abstract SetProperty<String> getProducers();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @TaskAction
    void writeGraph() {
        List<String> skipped = getProducers().get().stream()
                .filter(path -> !getCurrentBuild().get().hasReached(path)).sorted().toList();
        if (!skipped.isEmpty()) {
            throw new GradleException("A condition skipped " + String.join(", ", skipped)
                    + ". The test gate cannot compare class files or resources that may be older than their sources.");
        }
        // Before the engine reads them: a later step compares what it finds with this.
        Map<String, SortedSet<String>> classFiles = classFiles();
        runProjectEngine("graph", Map.of(
                "gateFiles", allGateFiles(),
                "output", path(getGraphFile())));
        getCurrentBuild().get().graphWritten(classFiles);
    }
}
