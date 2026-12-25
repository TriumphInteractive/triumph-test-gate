package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.GateFiles;
import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import com.triumphinteractive.testgate.gradle.internal.RunState;
import com.triumphinteractive.testgate.gradle.internal.TestSetup;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.UUID;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.jvm.toolchain.JavaInstallationMetadata;
import org.gradle.util.GradleVersion;
import org.gradle.work.DisableCachingByDefault;

/** An engine command that looks at the project. */
@DisableCachingByDefault(because = "Depends on the state of the Git repository")
public abstract class ProjectEngineTask extends EngineTask {

    @Nested
    public abstract ProjectLayoutSpec getProjectLayout();

    @Input
    public abstract Property<String> getPluginVersion();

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
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            JavaInstallationMetadata java = test.getJavaLauncher().get().getMetadata();
            result.put("java:" + test.getPath().get(), java.getJavaRuntimeVersion() + " " + java.getVendor());
        }
        return result;
    }

    Map<String, String> junitXml() {
        Map<String, String> result = new TreeMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            result.put(test.getPath().get(), Json.path(test.getJunitXml().get().getAsFile()));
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
     * with the test classes that the graph of this build describes.
     */
    RunState describeRun() {
        Map<String, SortedSet<String>> classFiles = classFiles();
        getCurrentBuild().get().requireGraph(getName(), classFiles);
        Map<String, Object> testTasks = new TreeMap<>();
        Map<String, Object> candidates = new TreeMap<>();
        // Tasks share most of their libraries, and a digest reads the whole file.
        Map<File, String> digests = new HashMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            String path = test.getPath().get();
            Set<File> directories = test.getClassesDirs().getFiles();
            SortedSet<String> all = classFiles.get(path);
            SortedSet<String> looked = TestSetup.candidates(directories, test.getCandidates().getFiles());
            candidates.put(path, looked);
            testTasks.put(path, new TreeMap<>(Map.of(
                    "discovery", new TreeMap<>(test.getDiscovery().get()),
                    "excluded", TestSetup.excluded(all, looked),
                    "classpath", new ArrayList<>(
                            TestSetup.classpath(test.getExternalClasspath().getFiles(), digests).values()))));
        }
        return new RunState(UUID.randomUUID().toString(), testTasks, candidates, new TreeMap<>(classFiles));
    }

    void deleteEarlierRun() {
        RunFiles.delete(getRunState().get().getAsFile());
        Map<File, String> owners = new HashMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            File reports = test.getJunitXml().get().getAsFile();
            String other = owners.put(reports, test.getPath().get());
            if (other != null) {
                throw new GradleException(other + " and " + test.getPath().get() + " write their reports to " + reports
                        + ". The test gate cannot tell them apart. Give each task its own directory.");
            }
            RunFiles.deleteIn(reports, "TEST-*.xml");
            RunFiles.delete(test.getExecutionMarker().get().getAsFile());
        }
        RunFiles.deleteIn(getShardsDirectory().get().getAsFile(), "*");
    }
}
