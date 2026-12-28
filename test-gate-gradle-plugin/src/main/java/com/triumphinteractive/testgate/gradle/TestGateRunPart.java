package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Keeps what the tests of one part of a gate run did in the directory of the run. It fails if one of them failed, but a
 * green part is no verdict: that comes from {@code testGateVerifyParts}.
 */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateRunPart extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @Internal
    public abstract DirectoryProperty getRunDirectory();

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    @TaskAction
    void finish() {
        getCurrentBuild().get().verdictStarted();
        RunState run = RunState.read(getRunState().get().getAsFile(), getCurrentBuild().get());
        // A disabled or skipped start leaves the state and the results of an earlier part.
        getCurrentBuild().get().requireRun(run.id(), getName(), "testGatePreparePart");
        // Also a task that the part gives nothing: only then is it known that its setup is the one of the plan.
        getCurrentBuild().get().requireSetupsCompared(getName(), run.testTasks().keySet(), "the plan");
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("gateFiles", allGateFiles());
        request.put("killSwitch", path(getKillSwitch()));
        request.put("auditLog", path(getAuditLog()));
        request.put("otherGateFiles", otherGateFiles());
        request.put("toolchain", toolchain());
        addRecordingPolicy(request);
        request.put("junitXml", junitXml());
        request.put("testOwners", testOwners());
        request.put("executions", executions());
        request.put("directory", Json.path(getRunDirectory().get().getAsFile()));
        request.put("attemptId", run.id());
        request.put("tests", run.partTests());
        runProjectEngine("finish-part", request);
    }
}
