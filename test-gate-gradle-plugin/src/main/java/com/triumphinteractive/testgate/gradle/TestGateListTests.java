package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Writes the test classes that the parts of a split recording have to run together. */
@UntrackedTask(because = "Each list has an id of its own")
public abstract class TestGateListTests extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @OutputFile
    public abstract RegularFileProperty getTestsFile();

    @TaskAction
    void list() {
        RunState now = describeRun();
        runProjectEngine("list-tests", Map.of(
                "headGraph", path(getHeadGraph()),
                "gateFiles", allGateFiles(),
                "testTasks", now.testTasks(),
                "output", path(getTestsFile())));
        getLogger().lifecycle("The list of the tests is in {}", getTestsFile().get().getAsFile());
    }
}
