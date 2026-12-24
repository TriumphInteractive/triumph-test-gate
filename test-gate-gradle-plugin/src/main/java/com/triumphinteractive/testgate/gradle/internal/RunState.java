package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.testing.Test;

/**
 * The setups of the test tasks at the start of a gate run or a recording. The tasks compare themselves with it, because
 * an action of the user can still change them after the engine was told about them.
 *
 * @param id        id of a recording; no meaning in a gate run, which has the id of the plan
 * @param testTasks test task path to its setup, as in a request for the engine
 */
public record RunState(String id, Map<String, Object> testTasks) {

    public void write(File file) {
        Json.write(file.toPath(), new TreeMap<>(Map.of("id", id, "testTasks", testTasks)));
    }

    public static RunState read(File file) {
        if (!file.isFile()) {
            throw new GradleException("The test gate has no " + file + ". Did a task of it fail or not run?");
        }
        Map<?, ?> json = Json.read(file);
        Map<String, Object> testTasks = new TreeMap<>();
        if (json.get("testTasks") instanceof Map<?, ?> setups) {
            setups.forEach((task, setup) -> testTasks.put((String) task, setup));
        }
        return new RunState((String) json.get("id"), testTasks);
    }

    void requireSameDiscovery(Test test) {
        Object before = testTasks.get(test.getPath()) instanceof Map<?, ?> setup ? setup.get("discovery") : null;
        Map<String, String> now = TestSetup.discovery(test);
        if (!now.equals(before)) {
            throw new GradleException("The filters or the options of " + test.getPath() + " changed while the build ran, "
                    + "for example in doFirst. The test gate needs them before. They were " + before + " and are " + now
                    + ".");
        }
    }

    static void writeMarker(File marker, String id) {
        Path file = marker.toPath();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, id);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }
}
