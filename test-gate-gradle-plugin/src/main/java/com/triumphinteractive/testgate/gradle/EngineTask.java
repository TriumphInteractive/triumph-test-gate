package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.JunitOptions;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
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
    private static final int CONFIGURATION_ERROR = 4;

    @Classpath
    public abstract ConfigurableFileCollection getToolsClasspath();

    /** Runs the engine, not the tests. Java 21 or later. */
    @Nested
    public abstract Property<JavaLauncher> getEngineLauncher();

    @Inject
    protected abstract ExecOperations getExecOperations();

    void runEngine(String command, Map<String, ?> members) {
        runEngine(command, members, null);
    }

    void runEngine(String command, Map<String, ?> members, OutputStream output) {
        Map<String, Object> request = new TreeMap<>(members);
        request.put("schemaVersion", 1);
        File file = new File(getTemporaryDir(), "request.json");
        Json.write(file.toPath(), request);
        // The engine says on standard error why it failed. That belongs into the failure of the task, which is all
        // that an IDE and the end of a long log show.
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        ExecResult result = getExecOperations().javaexec(spec -> {
            spec.setExecutable(getEngineLauncher().get().getExecutablePath().getAsFile().getPath());
            spec.classpath(getToolsClasspath());
            spec.getMainClass().set(MAIN_CLASS);
            spec.args(command, "--request", file.getPath());
            spec.setErrorOutput(errors);
            if (output != null) {
                spec.setStandardOutput(output);
            }
            spec.setIgnoreExitValue(true);
        });
        int exit = result.getExitValue();
        String message = engineMessage(errors, exit != 0);
        if (exit == GATE_FAILED) {
            throw new GradleException("The test gate failed (" + command + "):\n"
                    + (message.isEmpty() ? "The engine gave no reason." : message) + failureHint(message));
        }
        if (exit == CONFIGURATION_ERROR && !message.isEmpty()) {
            // One line that names the option and what is wrong with it. Nothing of ours makes it clearer.
            throw new GradleException(message);
        }
        if (exit != 0) {
            String ended = "The test gate engine ended with exit code " + exit + " (" + command + ")";
            throw new GradleException(message.isEmpty() ? ended + " and without a message. The gate counts as failed."
                    : message + "\n" + ended + ". The gate counts as failed.");
        }
        if (!message.isEmpty()) {
            getLogger().warn(message);
        }
    }

    // The Java launcher and HotSpot echo whole variables to stderr, even on success. They can contain
    // unrelated secrets. Keep the options in force, but never forward the startup banners as engine messages.
    private static String engineMessage(ByteArrayOutputStream errors, boolean failed) {
        // The launcher can use a different encoding for the value. Match only its ASCII prefix.
        StringBuilder message = new StringBuilder();
        int continuation = 0;
        lines: for (String line : errors.toString(StandardCharsets.UTF_8).lines().toList()) {
            if (continuation > 0) {
                continuation--;
                continue;
            }
            for (String variable : JunitOptions.VARIABLES) {
                if (line.startsWith("Picked up " + variable + ": ")
                        || line.startsWith("NOTE: Picked up " + variable + ": ")) {
                    if (failed) {
                        message.append("JVM options from ").append(variable).append('\n');
                    }
                    String value = System.getenv(variable);
                    continuation = value == null ? 0 : value.split("\\r\\n|\\r|\\n", -1).length - 1;
                    continue lines;
                }
            }
            message.append(line).append('\n');
        }
        return message.toString().strip();
    }

    /** Where to look next after a failed gate, as lines that follow the reasons of the engine. */
    String failureHint(String reasons) {
        return "";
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
