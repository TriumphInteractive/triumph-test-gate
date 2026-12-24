package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Nested;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.process.ExecOperations;
import org.gradle.process.ExecResult;
import org.gradle.work.DisableCachingByDefault;

/** Runs one command of the engine in its own process. */
@DisableCachingByDefault(because = "Depends on the state of the Git repository")
public abstract class EngineTask extends DefaultTask {

    static final String MAIN_CLASS = "com.triumphinteractive.testgate.core.cli.Main";

    private static final int GATE_FAILED = 2;

    @Classpath
    public abstract ConfigurableFileCollection getToolsClasspath();

    /** Runs the engine, not the tests. Java 21 or later. */
    @Nested
    public abstract Property<JavaLauncher> getEngineLauncher();

    @Inject
    protected abstract ExecOperations getExecOperations();

    void runEngine(String command, Map<String, ?> members) {
        Map<String, Object> request = new TreeMap<>(members);
        request.put("schemaVersion", 1);
        File file = new File(getTemporaryDir(), "request.json");
        Json.write(file.toPath(), request);
        ExecResult result = getExecOperations().javaexec(spec -> {
            spec.setExecutable(getEngineLauncher().get().getExecutablePath().getAsFile().getPath());
            spec.classpath(getToolsClasspath());
            spec.getMainClass().set(MAIN_CLASS);
            spec.args(command, "--request", file.getPath());
            spec.setIgnoreExitValue(true);
        });
        int exit = result.getExitValue();
        if (exit == GATE_FAILED) {
            throw new GradleException("The test gate failed (" + command + "). The reasons are in the output above.");
        }
        if (exit != 0) {
            throw new GradleException("The test gate engine broke down (" + command + ", exit code " + exit
                    + "). The gate counts as failed.");
        }
    }

    static List<String> paths(FileCollection files) {
        return files.getFiles().stream().map(Json::path).sorted().toList();
    }

    static String path(RegularFileProperty file) {
        return Json.path(file.get().getAsFile());
    }

    static String pathIfPresent(RegularFileProperty file) {
        return file.get().getAsFile().isFile() ? path(file) : null;
    }
}
