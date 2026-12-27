package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.ClassBytes;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Writes the dependency graph of the compiled project. */
@UntrackedTask(because = "Adapters may read any file of the project, and a stale graph would hide a change")
public abstract class TestGateGraph extends ProjectEngineTask {

    /** Tasks that write the classes and resources of the project. */
    @Input
    public abstract SetProperty<String> getProducers();

    /** Test task path to those of its class directories that no task of this build is known to write. */
    @Internal
    public abstract MapProperty<String, List<String>> getUnknownProducers();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @TaskAction
    void writeGraph() {
        getCurrentBuild().get().requireReached(getName(), getProducers().get());
        // Before the engine reads them: a later step compares what it finds with this.
        Map<String, SortedSet<String>> classFiles = classFiles();
        classFiles.forEach((test, files) -> checkClasses(test, files.isEmpty()));
        long start = System.nanoTime();
        ClassBytes bytes = new ClassBytes(classDirectories(), getCurrentBuild().get().digests());
        getLogger().info("Read the class directories in {} ms.", (System.nanoTime() - start) / 1_000_000);
        runProjectEngine("graph", Map.of(
                "gateFiles", allGateFiles(),
                "output", path(getGraphFile())));
        getCurrentBuild().get().graphWritten(classFiles, bytes);
    }

    /** A task without tests looks the same as one whose classes are not compiled yet, unless their writers are known. */
    private void checkClasses(String test, boolean empty) {
        List<String> unknown = getUnknownProducers().get().getOrDefault(test, List.of());
        String directories = String.join(", ", unknown);
        if (empty && !unknown.isEmpty() && !getOtherProjectsUnknown().get()) {
            throw new GradleException(test + " has no class file, and the test gate knows no task that writes to "
                    + directories + ". Its tests may not be compiled yet, and the gate would not miss them. "
                    + "Let the class directories of the task say which task builds them: use the classesDirs of a "
                    + "source set, or testClassesDirs = files(<directory>).builtBy(<task>), where the task, or one that "
                    + "it depends on, declares the directory as its output. If the task has no tests, "
                    + "leave it out of testGate.testTasks.");
        }
        if (empty) {
            getLogger().lifecycle("Note: {} has no class file, so it has no tests.", test);
        } else if (!unknown.isEmpty() && !getOtherProjectsUnknown().get()) {
            getLogger().lifecycle("Note: the test gate knows no task that writes to {}, where {} has its tests. "
                    + "Classes there can be older than their sources, or missing. Declare the task with builtBy, "
                    + "and its outputs.",
                    directories, test);
        }
    }
}
