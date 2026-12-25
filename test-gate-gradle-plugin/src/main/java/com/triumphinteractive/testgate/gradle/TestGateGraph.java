package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.ClassBytes;
import java.util.Map;
import java.util.SortedSet;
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
        getCurrentBuild().get().requireReached(getName(), getProducers().get());
        // Before the engine reads them: a later step compares what it finds with this.
        Map<String, SortedSet<String>> classFiles = classFiles();
        long start = System.nanoTime();
        ClassBytes bytes = new ClassBytes(classDirectories(), getCurrentBuild().get().digests());
        getLogger().info("Read the class directories in {} ms.", (System.nanoTime() - start) / 1_000_000);
        runProjectEngine("graph", Map.of(
                "gateFiles", allGateFiles(),
                "output", path(getGraphFile())));
        getCurrentBuild().get().graphWritten(classFiles, bytes);
    }
}
