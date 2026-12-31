package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Gives the verdict on a gate run in parts, and writes the receipt. It runs no test: {@code testGatePlan} makes the
 * plan once more in this build, and the parts count only if it is the one that they followed.
 */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateVerifyParts extends VerdictTask {

    /** The directory of the run. The engine looks at it without following a link. */
    @Internal
    public abstract DirectoryProperty getRunDirectory();

    /** What {@code testGateStartParts} printed. The directory alone could be the one of an earlier run. */
    @Input
    public abstract Property<String> getRunId();

    /** The tries whose builds broke off, as the user says. */
    @Input
    public abstract SetProperty<String> getUnfinished();

    @TaskAction
    void verify() {
        getCurrentBuild().get().verdictStarted();
        // After this, the end of a task cannot remove the new receipt any more.
        getCurrentBuild().get().removeEarlierResult();
        RunFiles.delete(getReceiptFile().get().getAsFile());
        RunFiles.delete(getSummaryFile().get().getAsFile());
        // A disabled or skipped testGatePlan leaves the plan of an earlier build, which can be the one of the run.
        getCurrentBuild().get().requireRun(PlannedTests.planId(getSelectionFile().get().getAsFile(),
                getCurrentBuild().get()), getName(), "testGatePlan");
        RunState now = RunState.read(getRunState().get().getAsFile(), getCurrentBuild().get());
        Map<String, Object> request = request();
        request.put("testTasks", now.testTasks());
        request.put("candidates", now.candidates());
        request.put("run", new TreeMap<>(Map.of("directory", Json.path(getRunDirectory().get().getAsFile()),
                "id", getRunId().get(), "unfinished", new TreeSet<>(getUnfinished().get()))));
        // The engine replaces the plan of this build by the one of the run, which the receipt is about.
        runProjectEngine("verify-parts", request);
    }
}
