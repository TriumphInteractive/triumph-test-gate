package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Decides which tests have to run, and deletes what an earlier run left behind. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGatePlan extends ProjectEngineTask {

    private static final Set<String> MODES = Set.of("preflight", "shadow", "authoritative");

    @Input
    public abstract Property<String> getMode();

    @Input
    public abstract Property<Boolean> getForceFull();

    @Input
    public abstract Property<String> getBaseRef();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @Internal
    public abstract RegularFileProperty getBaselineCoverage();

    @Internal
    public abstract RegularFileProperty getBaselineGraph();

    @Internal
    public abstract RegularFileProperty getBaselineReceipt();

    @Input
    public abstract Property<Boolean> getRequireSealed();

    @Input
    public abstract SetProperty<String> getAlwaysFullRun();

    @Input
    public abstract SetProperty<String> getDisabledRules();

    @Input
    public abstract SetProperty<String> getIgnored();

    @Input
    public abstract Property<Boolean> getEscalateOnBootSetTouch();

    @Input
    public abstract Property<Boolean> getEnforceAppendOnlyTestEdits();

    @Input
    public abstract SetProperty<String> getCanaries();

    @Input
    public abstract MapProperty<String, List<String>> getSourceReadingTests();

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    /** Receipt of an earlier run. Deleted, because it does not belong to the new plan. */
    @Internal
    public abstract RegularFileProperty getRunReceipt();

    @OutputFile
    public abstract RegularFileProperty getSelectionFile();

    @TaskAction
    void plan() {
        RunFiles.delete(getSelectionFile().get().getAsFile());
        RunFiles.delete(getRunReceipt().get().getAsFile());
        deleteEarlierRun();
        if (!MODES.contains(getMode().get())) {
            throw new GradleException("testGate.mode is '" + getMode().get() + "', but must be one of "
                    + new TreeSet<>(MODES) + ".");
        }

        Map<String, Object> sourceReadingTests = new TreeMap<>();
        getSourceReadingTests().get().forEach((test, globs) -> {
            List<String> strings = new ArrayList<>();
            // Groovy scripts can put GStrings into the inner lists.
            for (Object glob : globs) {
                strings.add(String.valueOf(glob));
            }
            sourceReadingTests.put(test, strings);
        });
        Map<String, Object> policy = new TreeMap<>();
        policy.put("alwaysFullRun", sorted(getAlwaysFullRun()));
        policy.put("disabledRules", sorted(getDisabledRules()));
        policy.put("ignored", sorted(getIgnored()));
        policy.put("escalateOnBootSetTouch", getEscalateOnBootSetTouch().get());
        policy.put("enforceAppendOnlyTestEdits", getEnforceAppendOnlyTestEdits().get());
        policy.put("canaries", sorted(getCanaries()));
        policy.put("sourceReadingTests", sourceReadingTests);

        RunState run = describeRun();
        run.write(getRunState().get().getAsFile());
        Map<String, Object> request = new TreeMap<>();
        request.put("mode", getMode().get());
        request.put("forceFull", getForceFull().get());
        request.put("baseRef", getBaseRef().getOrNull());
        request.put("headGraph", path(getHeadGraph()));
        request.put("baseline", baseline(getBaselineCoverage(), getBaselineGraph(), getBaselineReceipt(),
                getRequireSealed()));
        request.put("toolchain", toolchain());
        request.put("testTasks", run.testTasks());
        request.put("policy", policy);
        request.put("killSwitch", path(getKillSwitch()));
        request.put("auditLog", path(getAuditLog()));
        request.put("otherGateFiles", otherGateFiles());
        request.put("output", path(getSelectionFile()));
        runProjectEngine("plan", request);
    }

    static Map<String, Object> baseline(RegularFileProperty coverage, RegularFileProperty graph,
            RegularFileProperty receipt, Property<Boolean> requireSealed) {
        Map<String, Object> result = new TreeMap<>();
        result.put("coverage", pathIfPresent(coverage));
        result.put("graph", pathIfPresent(graph));
        result.put("receipt", pathIfPresent(receipt));
        result.put("requireSealed", requireSealed.get());
        return result;
    }

    private static List<String> sorted(SetProperty<String> values) {
        return new ArrayList<>(new TreeSet<>(values.get()));
    }
}
