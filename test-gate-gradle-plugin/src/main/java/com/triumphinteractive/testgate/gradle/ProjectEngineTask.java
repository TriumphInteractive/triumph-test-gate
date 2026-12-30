package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.GateFiles;
import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.JunitOptions;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import com.triumphinteractive.testgate.gradle.internal.TestClassPaths;
import com.triumphinteractive.testgate.gradle.internal.TestSetup;
import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;

import org.gradle.util.GradleVersion;
import org.gradle.work.DisableCachingByDefault;

/** An engine command that looks at the project. */
@DisableCachingByDefault(because = "Depends on the state of the Git repository")
public abstract class ProjectEngineTask extends EngineTask {

    @Nested
    public abstract ProjectLayoutSpec getProjectLayout();

    @Input
    public abstract Property<String> getPluginVersion();

    @Input
    public abstract SetProperty<String> getPerCallCallbacks();

    /** Only this part of the policy is also needed when recording and verifying. */
    Map<String, Object> recordingPolicy() {
        Map<String, Object> policy = new TreeMap<>();
        Set<String> callbacks = getPerCallCallbacks().get();
        if (!callbacks.isEmpty()) {
            policy.put("perCallCallbacks", new TreeSet<>(callbacks));
        }
        return policy;
    }

    void addRecordingPolicy(Map<String, Object> request) {
        Map<String, Object> policy = recordingPolicy();
        if (!policy.isEmpty()) {
            request.put("policy", policy);
        }
    }

    /** Where recording test JVMs write. */
    @Internal
    public abstract DirectoryProperty getShardsDirectory();

    /** Baseline, kill-switch, and audit log of this project. */
    @Internal
    public abstract ConfigurableFileCollection getGateFiles();

    @Internal
    public abstract Property<GateFiles> getAllGateFiles();

    /** Files of the gates in this build. They do not make the working tree dirty. */
    List<String> allGateFiles() {
        return paths(getGateFiles().plus(getAllGateFiles().get().getParameters().getFiles()));
    }

    /** They are no change of this project. */
    List<String> otherGateFiles() {
        return paths(getAllGateFiles().get().getParameters().getFiles().minus(getGateFiles()));
    }

    /** The setups of the test tasks when the run started. */
    @Internal
    public abstract RegularFileProperty getRunState();

    /** What the tasks before this one have done in this build. */
    @Internal
    public abstract Property<CurrentBuild> getCurrentBuild();

    /** Tells what the entries of a test class path are. */
    @Internal
    public abstract Property<TestClassPaths> getClassPaths();

    /** Tasks of this build that the class paths of the test tasks are built by. */
    @Internal
    public abstract SetProperty<String> getClassPathProducers();

    /** Whether Gradle keeps the tasks of other projects out of sight: with isolated projects. */
    @Internal
    public abstract Property<Boolean> getOtherProjectsUnknown();

    void runProjectEngine(String command, Map<String, ?> members) {
        Map<String, Object> request = new TreeMap<>(members);
        request.put("project", getProjectLayout().toJson());
        runEngine(command, request);
    }

    Map<String, String> toolchain() {
        Map<String, String> result = new TreeMap<>();
        result.put("gradle", GradleVersion.current().getVersion());
        result.put("os", System.getProperty("os.name"));
        result.put("arch", System.getProperty("os.arch"));
        result.put("plugin", getPluginVersion().get());
        // Not the Java that runs the tests: that is among the settings of each task, where another Java is one
        // difference of that task, and the engine still compares the run with the baseline.
        return result;
    }

    /**
     * The files that the tests of a task load from, in order: its class path, and what the manifests of the jars
     * there add to it. Asked when a task runs, after the tasks that build these files.
     */
    List<File> testClasspath(TestTaskSpec test) {
        return getClassPaths().get().files(test.getClasspath().getFiles(), getCurrentBuild().get().digests());
    }

    /** Test task path to the copies of its reports, which nothing else writes. */
    Map<String, String> junitXml() {
        Map<String, String> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), Json.path(test.getOwnReports().get().getAsFile()));
        }
        return result;
    }

    /** Test task path to the file of its test owners. */
    Map<String, String> testOwners() {
        Map<String, String> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), Json.path(test.getTestOwners().get().getAsFile()));
        }
        return result;
    }

    Map<String, String> executions() {
        Map<String, String> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), Json.path(test.getExecutionMarker().get().getAsFile()));
        }
        return result;
    }

    /** The directories with the compiled code of the project, which the engine reads for the graph. */
    Set<File> classDirectories() {
        Set<File> result = new LinkedHashSet<>(getProjectLayout().getMainClassesDirs().getFiles());
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.addAll(test.getClassesDirs().getFiles());
        }
        return result;
    }

    /** Test task path to the class files in its class directories. */
    Map<String, SortedSet<String>> classFiles() {
        Map<String, SortedSet<String>> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), TestSetup.classFiles(test.getClassesDirs().getFiles()));
        }
        return result;
    }

    /**
     * The setups as the user configured them. A run starts with them, so this has to happen before any test task, and
     * with the test classes that the graph of this build describes. Every task is described, also one that the plan
     * then gives nothing to do: a changed class path is a reason to run it.
     */
    RunState describeRun() {
        CurrentBuild build = getCurrentBuild().get();
        Map<String, Set<File>> classPathFiles = new TreeMap<>();
        Set<String> uncompared = new TreeSet<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            classPathFiles.put(test.getPath().get(), new LinkedHashSet<>(testClasspath(test)));
            uncompared.addAll(test.getUncomparedSystemProperties().get());
        }
        if (!uncompared.isEmpty()) {
            getLogger().info("Test system properties not compared: {}", uncompared);
        }
        build.requireNoLeftovers(getName(), getClassPathProducers().get(), classPathFiles);
        if (getOtherProjectsUnknown().get()) {
            getLogger().lifecycle("Isolated projects are on: the test gate cannot see the tasks of other projects "
                    + "that build the class paths of the test tasks, so it does not notice if a condition skips one "
                    + "of them and its old output is tested. It also knows nothing about the code of these "
                    + "projects, so every change there runs all tests.");
        }
        long start = System.nanoTime();
        Map<String, SortedSet<String>> classFiles = classFiles();
        build.requireGraph(getName(), classFiles);
        Map<String, Object> testTasks = new TreeMap<>();
        Map<String, Object> candidates = new TreeMap<>();
        TestClassPaths classPaths = getClassPaths().get();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            String path = test.getPath().get();
            Set<File> directories = test.getClassesDirs().getFiles();
            SortedSet<String> all = classFiles.get(path);
            SortedSet<String> looked = TestSetup.candidates(directories, test.getCandidates().getFiles());
            candidates.put(path, looked);
            if (looked.isEmpty() && !all.isEmpty()) {
                getLogger().lifecycle("Note: the include and exclude patterns of {} leave out every class file in its "
                        + "class directories ({}), so it runs no test. Is there a typing error in a pattern?", path,
                        all.size());
            }
            // Now and not when the build was configured: a task that this one depends on may have written a file.
            List<String> junitOptions = JunitOptions.read(path, test.getJunitSystemProperties().get(),
                    test.getJunitArguments().get(), test.getWorkingDirectory().get().getAsFile(),
                    getProjectLayout().getProjectDirectory().get().getAsFile(), System::getenv,
                    JunitOptions.isOpenJ9(test.getJavaLauncher().get().getMetadata()));
            testTasks.put(path, new TreeMap<>(Map.of(
                    "discovery", TestSetup.whenRun(test.getDiscovery().get(),
                            test.getJavaLauncher().get().getMetadata(), junitOptions),
                    "excluded", TestSetup.excluded(all, looked),
                    "classpath", classPaths.entries(test.getClasspath().getFiles(), path, build.digests()))));
        }
        getLogger().info("Compared the class directories with the graph and described {} test tasks in {} ms. Class "
                + "directories and class paths of this build so far: {}.", testTasks.size(),
                (System.nanoTime() - start) / 1_000_000, build.digests().counts());
        return new RunState(UUID.randomUUID().toString(), testTasks, candidates, new TreeMap<>(classFiles), null);
    }

    void deleteEarlierRun() {
        RunFiles.delete(getRunState().get().getAsFile());
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            // Also where the task itself writes, so that nobody reads the reports of an earlier run as new ones. The
            // directory can be that of another task as well; only the reports go.
            RunFiles.deleteIn(test.getJunitXml().get().getAsFile(), "TEST-*.xml");
            RunFiles.deleteIn(test.getOwnReports().get().getAsFile(), "*");
            RunFiles.deleteEvidence(test.getExecutionMarker().get().getAsFile(),
                    test.getTestOwners().get().getAsFile());
        }
        RunFiles.deleteIn(getShardsDirectory().get().getAsFile(), "*");
    }
}
