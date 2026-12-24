package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import com.triumphinteractive.testgate.gradle.internal.RunFiles;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/** Turns the shards of a recording run into a new baseline. */
@UntrackedTask(because = "Depends on the state of the Git repository")
public abstract class TestGateMergeCoverage extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @OutputFile
    public abstract RegularFileProperty getCoverageFile();

    @OutputFile
    public abstract RegularFileProperty getGraphFile();

    @OutputFile
    public abstract RegularFileProperty getReceiptFile();

    @TaskAction
    void merge() throws IOException {
        // The engine writes next to the request first, so that a failed merge does not damage the current baseline.
        File coverage = new File(getTemporaryDir(), "coverage.json");
        File graph = new File(getTemporaryDir(), "graph.json");
        File receipt = new File(getTemporaryDir(), "receipt.json");
        RunFiles.delete(coverage);
        RunFiles.delete(graph);
        RunFiles.delete(receipt);

        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("shards", Json.path(getShardsDirectory().get().getAsFile()));
        request.put("junitXml", junitXml());
        request.put("toolchain", toolchain());
        request.put("outputCoverage", Json.path(coverage));
        request.put("outputGraph", Json.path(graph));
        request.put("outputReceipt", Json.path(receipt));
        runProjectEngine("merge", request);

        // The receipt seals the other two, so it goes first and comes back last.
        RunFiles.delete(getReceiptFile().get().getAsFile());
        move(coverage, getCoverageFile());
        move(graph, getGraphFile());
        move(receipt, getReceiptFile());
        getLogger().lifecycle("New baseline: {}", getReceiptFile().get().getAsFile().getParentFile());
    }

    private static void move(File source, RegularFileProperty target) throws IOException {
        if (!source.isFile()) {
            throw new GradleException("The test gate engine did not write " + source.getName() + ".");
        }
        Path file = target.get().getAsFile().toPath();
        Files.createDirectories(file.getParent());
        Files.move(source.toPath(), file, StandardCopyOption.REPLACE_EXISTING);
    }
}
