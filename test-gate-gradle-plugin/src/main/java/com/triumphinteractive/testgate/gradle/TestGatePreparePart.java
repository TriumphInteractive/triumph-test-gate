package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.io.File;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Shows, before a test runs, that this checkout is the one of the plan, and leaves the file of a started try in the
 * directory of the run.
 */
@UntrackedTask(because = "Starts a part of a gate run")
public abstract class TestGatePreparePart extends ProjectEngineTask {

    @Internal
    public abstract RegularFileProperty getHeadGraph();

    @Internal
    public abstract RegularFileProperty getPartFile();

    @Internal
    public abstract DirectoryProperty getRunDirectory();

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    @TaskAction
    void prepare() {
        getCurrentBuild().get().removeEarlierResult();
        deleteEarlierRun();
        RunState run = describeRun().asPart();
        File output = new File(getTemporaryDir(), "part.json");
        Map<String, Object> ofRun = new TreeMap<>();
        ofRun.put("directory", Json.path(getRunDirectory().get().getAsFile()));
        ofRun.put("attemptId", run.id());
        ofRun.put("candidates", run.candidates());
        ofRun.put("toolchain", toolchain());
        addRecordingPolicy(ofRun);
        ofRun.put("killSwitch", path(getKillSwitch()));
        ofRun.put("auditLog", path(getAuditLog()));
        ofRun.put("otherGateFiles", otherGateFiles());
        runProjectEngine("start-part", Map.of(
                "headGraph", path(getHeadGraph()),
                "gateFiles", allGateFiles(),
                "testTasks", run.testTasks(),
                "part", path(getPartFile()),
                "run", ofRun,
                "output", Json.path(output)));
        // The only moment at which the part file is read: the tests that run and the tests that the result names are
        // the same, whatever happens to the file.
        run.having(Json.read(output)).write(getRunState().get().getAsFile(), getCurrentBuild().get());
        getCurrentBuild().get().runStarted(run.id());
        getCurrentBuild().get().expectVerdict("testGateRunPart");
    }
}
