package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.OtherProjects;
import com.triumphinteractive.testgate.gradle.internal.PlannedTests;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import com.triumphinteractive.testgate.gradle.internal.TaskInputs;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Decides which tests have to run. If its tests run in the same build, it first deletes what an earlier run left
 * behind; alone it is a preview that only writes {@code selection.json}.
 */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGatePlan extends ProjectEngineTask {

    /** Name of the Gradle property that sets the mode from outside of the build script. */
    static final String MODE_PROPERTY = "testGateMode";

    static final Set<String> MODES = Set.of("preflight", "shadow", "authoritative");

    @Input
    public abstract Property<String> getMode();

    /** {@code -PtestGateMode}. It is the default of the mode, and must agree with a mode that the build script sets. */
    @Input
    @Optional
    public abstract Property<String> getRequestedMode();

    /** Whether no test of this plan runs in this build. Then the plan leaves the results of the last run alone. */
    @Internal
    public abstract Property<Boolean> getPreview();

    /** The directory of a run in parts that starts with this plan. Absent in every other build. */
    @Internal
    public abstract DirectoryProperty getStartedRun();

    /** The directory of a run in parts that ends in this build. It has the plan that this one is compared with. */
    @Internal
    public abstract DirectoryProperty getRepeatedRun();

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
    public abstract Property<String> getBodyChanges();

    @Input
    public abstract Property<Boolean> getEnforceAppendOnlyTestEdits();

    @Input
    public abstract SetProperty<String> getCanaries();

    @Input
    public abstract MapProperty<String, List<String>> getSourceReadingTests();

    /** What the tasks before the tests have to do with the other projects of the build. */
    @Internal
    public abstract Property<OtherProjects> getOtherProjects();

    /** What tasks of this project read that can still run. Not present if there is no other project. */
    @Internal
    public abstract Property<TaskInputs> getTaskInputs();

    @Internal
    public abstract RegularFileProperty getKillSwitch();

    @Internal
    public abstract RegularFileProperty getAuditLog();

    @OutputFile
    public abstract RegularFileProperty getSelectionFile();

    /** Concise Markdown report for pull request and CI summaries. */
    @Internal
    public abstract RegularFileProperty getSummaryFile();

    @TaskAction
    void plan() {
        RunFiles.delete(getSelectionFile().get().getAsFile());
        if (getSummaryFile().isPresent()) {
            RunFiles.delete(getSummaryFile().get().getAsFile());
        }
        boolean inParts = getStartedRun().isPresent() || getRepeatedRun().isPresent();
        if (!getPreview().get()) {
            getCurrentBuild().get().removeEarlierResult();
            if (!inParts) {
                // No test runs in this build otherwise, and somebody may still read the reports of a part.
                deleteEarlierRun();
            }
        }
        String mode = getMode().get();
        String requested = getRequestedMode().getOrNull();
        if (requested != null && !requested.equals(mode)) {
            throw new GradleException("-P" + MODE_PROPERTY + "=" + requested + " has no effect: the build script sets "
                    + "testGate.mode to '" + mode + "'. Remove that line, and the property decides.");
        }
        if (!MODES.contains(mode)) {
            throw new GradleException((requested == null ? "testGate.mode" : "-P" + MODE_PROPERTY) + " is '" + mode
                    + "', but must be one of " + new TreeSet<>(MODES) + ".");
        }

        Map<String, Object> sourceReadingTests = new TreeMap<>();
        getSourceReadingTests().get().forEach((test, globs) -> {
            List<String> strings = new ArrayList<>();
            // Groovy scripts can put GStrings into the inner lists.
            for (Object glob : globs) {
                strings.add(String.valueOf(glob));
            }
            sourceReadingTests.put(test, strings);
            requireGlobs("testGate.policy.sourceReadingTests", strings);
        });
        requireGlobs("testGate.policy.alwaysFullRun.paths", getAlwaysFullRun().get());
        requireGlobs("testGate.policy.ignored", getIgnored().get());
        RunState run = describeRun();
        requireTests("testGate.policy.canaries", getCanaries().get(), run);
        requireTests("testGate.policy.sourceReadingTests", sourceReadingTests.keySet(), run);
        if (!getPreview().get()) {
            run.write(getRunState().get().getAsFile(), getCurrentBuild().get());
        }

        Map<String, Object> policy = recordingPolicy();
        policy.put("alwaysFullRun", sorted(getAlwaysFullRun()));
        policy.put("disabledRules", sorted(getDisabledRules()));
        policy.put("ignored", sorted(getIgnored()));
        policy.put("escalateOnBootSetTouch", getEscalateOnBootSetTouch().get());
        policy.put("bodyChanges", getBodyChanges().get());
        policy.put("enforceAppendOnlyTestEdits", getEnforceAppendOnlyTestEdits().get());
        policy.put("canaries", sorted(getCanaries()));
        policy.put("sourceReadingTests", sourceReadingTests);

        Map<String, Object> request = new TreeMap<>();
        request.put("mode", mode);
        request.put("forceFull", getForceFull().get());
        request.put("baseRef", getBaseRef().getOrNull());
        request.put("headGraph", path(getHeadGraph()));
        request.put("baseline", baseline(getBaselineCoverage(), getBaselineGraph(), getBaselineReceipt(),
                getRequireSealed()));
        request.put("toolchain", toolchain());
        request.put("testTasks", run.testTasks());
        request.put("candidates", run.candidates());
        request.put("testClasspath", testClasspath());
        request.put("policy", policy);
        request.put("killSwitch", path(getKillSwitch()));
        request.put("auditLog", path(getAuditLog()));
        request.put("otherGateFiles", otherGateFiles());
        if (getStartedRun().isPresent()) {
            request.put("startRun", Map.of("directory", Json.path(getStartedRun().get().getAsFile())));
        }
        if (getRepeatedRun().isPresent()) {
            request.put("repeatRun", Json.path(getRepeatedRun().get().getAsFile()));
        }
        CurrentBuild current = getCurrentBuild().get();
        if (getTaskInputs().isPresent()) {
            getTaskInputs().get().look(current);
        }
        OtherProjects.Answer others = getOtherProjects().get().ask(current.reads());
        putDirectories(request, "unrelatedSourceDirs", others.unrelatedDirs());
        putDirectories(request, "notFollowedDirs", others.notFollowedDirs());
        putDirectories(request, "dependencySourceDirs", others.sourceDirs());
        others.notes().forEach((project, reason) -> getLogger().lifecycle(
                "Note: every change in {} runs all tests: {}.", project, reason));
        request.put("output", path(getSelectionFile()));
        if (getSummaryFile().isPresent()) {
            request.put("summary", path(getSummaryFile()));
        }
        request.put("appendStepSummary", getPreview().get());
        runProjectEngine("plan", request);
        if (!getPreview().get()) {
            File selection = getSelectionFile().get().getAsFile();
            CurrentBuild build = getCurrentBuild().get();
            PlannedTests.planned(selection, build);
            // Also if a condition skips the tests themselves.
            if (getRepeatedRun().isPresent()) {
                build.expectVerdict("testGateVerifyParts");
            } else if (!inParts && run.testTasks().keySet().stream()
                    .anyMatch(task -> !PlannedTests.read(selection, task, build).nothingToRun())) {
                build.expectVerdict("testGateVerify");
            }
        }
        adviseOnJarContent();
        if (PlannedTests.reasons(getSelectionFile().get().getAsFile(), "TEST_DISCOVERY_CHANGED").stream()
                .anyMatch(reason -> reason.contains("defaultCharacterEncoding was "))) {
            getLogger().lifecycle("To keep the test charset the same across launchers, set "
                    + "defaultCharacterEncoding = 'UTF-8' on the Test task and record a new baseline.");
        }
        if (!getBaselineCoverage().get().getAsFile().isFile()) {
            getLogger().lifecycle("There is no baseline at {}. Record one at a clean commit with: "
                    + "testGateMergeCoverage -PtestGateCollect=true", getBaselineCoverage().get().getAsFile());
        }
    }

    private static void putDirectories(Map<String, Object> request, String member, Set<String> directories) {
        if (!directories.isEmpty()) {
            request.put(member, directories.stream().map(directory -> Json.path(new File(directory))).toList());
        }
    }

    /**
     * Test task path to the files and directories that its tests run with, in order. The engine looks there for the
     * class file of an annotation of a library, to see what it is composed of. Asked now, when the tasks that build
     * the class paths have run.
     */
    private Map<String, List<String>> testClasspath() {
        Map<String, List<String>> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), testClasspath(test).stream().map(Json::path).toList());
        }
        return result;
    }

    /**
     * The engine says which entry of a class path differs from the baseline. A value in a jar of the project that is
     * new in every build makes every run a full run, and what to do about that is the business of a build script.
     */
    private void adviseOnJarContent() {
        List<String> reasons = PlannedTests.reasons(getSelectionFile().get().getAsFile(), "TEST_CLASSPATH_CHANGED");
        for (String jar : getClassPaths().get().jarNames()) {
            if (reasons.stream().anyMatch(reason -> reason.contains(jar + "!"))) {
                getLogger().lifecycle("Note: {} has other content than in the baseline, apart from "
                        + "its classes, so all tests run. A value that is new in every build, such as a build time or "
                        + "a commit in the manifest, does that in every run. Add such values only to the archive that "
                        + "is released, or give the test task the directories in the place of the jar "
                        + "(sourceSets.main.output).", jar.startsWith(":") ? jar : jar + " of this project");
            }
        }
    }

    /**
     * The engine checks globs as well. Here the failure can name the option. Both follow the cases in
     * docs/glob-cases.json: a glob that is accepted but can match no path would turn a rule off without a word.
     */
    static void requireGlobs(String option, Iterable<String> globs) {
        for (String glob : globs) {
            String problem = null;
            if (glob.isBlank() || glob.startsWith("/") || glob.endsWith("/") || glob.contains("//")) {
                problem = "which is not a path below the root of the Git repository without a slash at its end";
            } else if (!glob.equals(glob.strip())) {
                problem = "which starts or ends with white space";
            }
            // Git reports no path with such a segment, so the glob would match nothing.
            for (String segment : glob.split("/")) {
                if (segment.equals(".") || segment.equals("..")) {
                    problem = "which has the path segment '" + segment + "'";
                }
            }
            for (char unsupported : "?{}[]\\!".toCharArray()) {
                if (glob.indexOf(unsupported) >= 0) {
                    problem = "which uses '" + unsupported + "'";
                }
            }
            if (problem != null) {
                throw new GradleException(option + " has the glob '" + glob + "', " + problem + ". A glob is a path "
                        + "relative to the root of the Git repository, in which * stands for a part of a name and ** "
                        + "for any number of directories. Nothing else is special.");
            }
        }
    }

    /** A name that no task looks at is a typing mistake, or a test that the patterns of its task leave out. */
    private static void requireTests(String option, Iterable<String> classes, RunState run) {
        for (String test : classes) {
            if (!run.hasCandidate(test)) {
                throw new GradleException(option + " names " + test + ", which is not a class that " + String.join(
                        " or ", run.candidates().keySet()) + " looks for tests in. It must be the fully qualified name "
                        + "of a top-level test class.");
            }
        }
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
