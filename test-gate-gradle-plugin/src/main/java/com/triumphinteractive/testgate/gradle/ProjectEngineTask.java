package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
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

    void deleteEarlierRun() {
        Map<File, String> owners = new HashMap<>();
        for (TestTaskSpec test : getProjectLayout().getTestTasks().get()) {
            File reports = test.getJunitXml().get().getAsFile();
            String other = owners.put(reports, test.getPath().get());
            if (other != null) {
                throw new GradleException(other + " and " + test.getPath().get() + " write their reports to " + reports
                        + ". The test gate cannot tell them apart. Give each task its own directory.");
            }
            RunFiles.deleteIn(reports, "*.xml");
            RunFiles.delete(test.getExecutionMarker().get().getAsFile());
        }
        RunFiles.deleteIn(getShardsDirectory().get().getAsFile(), "*");
    }
}
