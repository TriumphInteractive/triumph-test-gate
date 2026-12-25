package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.tasks.testing.Test;

/**
 * The setups of the test tasks at the start of a gate run or a recording. The tasks compare themselves with it, because
 * an action of the user can still change them after the engine was told about them.
 *
 * @param id         id of a recording; no meaning in a gate run, which has the id of the plan
 * @param testTasks  test task path to its setup, as in a request for the engine
 * @param candidates test task path to the class files that the task looks at
 */
public record RunState(String id, Map<String, Object> testTasks, Map<String, Object> candidates) {

    public void write(File file) {
        Json.write(file.toPath(), new TreeMap<>(Map.of("id", id, "testTasks", testTasks, "candidates", candidates)));
    }

    public static RunState read(File file) {
        if (!file.isFile()) {
            throw new GradleException("The test gate has no " + file + ". Did a task of it fail or not run?");
        }
        Map<?, ?> json = Json.read(file);
        return new RunState((String) json.get("id"), byTask(json.get("testTasks")), byTask(json.get("candidates")));
    }

    private static Map<String, Object> byTask(Object value) {
        Map<String, Object> result = new TreeMap<>();
        if (value instanceof Map<?, ?> tasks) {
            tasks.forEach((task, setup) -> result.put((String) task, setup));
        }
        return result;
    }

    /**
     * Called after the tests, because an action of the user can run before or after a first action of ours.
     *
     * @param own     what the class path has from the project itself and from the test gate
     * @param planned tells which of the class files the test gate left in the task
     */
    void requireSameSetup(Test test, FileCollection own, Predicate<String> planned) {
        Map<?, ?> before = testTasks.get(test.getPath()) instanceof Map<?, ?> setup ? setup : Map.of();
        Map<String, String> discovery = TestSetup.discovery(test);
        if (!discovery.equals(before.get("discovery"))) {
            throw new GradleException("The filters or the options of " + test.getPath() + " changed while the build ran, "
                    + "for example in doFirst. The test gate needs them before. They were " + before.get("discovery")
                    + " and are " + discovery + ".");
        }

        // A pattern can be a closure, which the options above do not show.
        SortedSet<String> expected = new TreeSet<>(strings(candidates.get(test.getPath())));
        expected.removeIf(planned.negate());
        SortedSet<String> actual =
                TestSetup.candidates(test.getTestClassesDirs().getFiles(), test.getCandidateClassFiles().getFiles());
        if (!actual.equals(expected)) {
            SortedSet<String> changed = new TreeSet<>(expected);
            changed.addAll(actual);
            changed.removeIf(name -> expected.contains(name) && actual.contains(name));
            throw new GradleException("The classes that " + test.getPath() + " looks at changed while the build ran, "
                    + "for example with an exclude in doFirst. The test gate needs them before. Different are: "
                    + String.join(", ", changed) + ".");
        }

        List<String> classpath = TestSetup.classpath(test.getClasspath().minus(own).getFiles(), new HashMap<>());
        List<String> planClasspath = strings(before.get("classpath"));
        if (!classpath.equals(planClasspath)) {
            throw new GradleException("The class path of " + test.getPath() + " changed while the build ran, for example "
                    + "in doFirst or by the tests themselves. The test gate needs it before. It was " + planClasspath
                    + " and is " + classpath + ".");
        }
    }

    private static List<String> strings(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof Collection<?> values) {
            values.forEach(element -> result.add((String) element));
        }
        return result;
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
