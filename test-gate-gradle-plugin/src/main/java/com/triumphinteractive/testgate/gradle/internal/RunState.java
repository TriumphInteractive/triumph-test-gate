package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.testing.Test;

/**
 * The setups of the test tasks at the start of a gate run or a recording. The tasks compare themselves with it, because
 * an action of the user can still change them after the engine was told about them.
 *
 * @param id         id of a recording; no meaning in a gate run, which has the id of the plan
 * @param testTasks  test task path to its setup, as in a request for the engine
 * @param candidates test task path to the class files that the task looks at
 * @param classFiles test task path to all class files in its class directories
 */
public record RunState(String id, Map<String, Object> testTasks, Map<String, Object> candidates,
        Map<String, Object> classFiles) {

    private static final String ADVICE = " The test gate reads this before the tests start. Set it while the build is "
            + "configured, not in doFirst or in another task action.";

    public void write(File file) {
        Json.write(file.toPath(), new TreeMap<>(Map.of("id", id, "testTasks", testTasks, "candidates", candidates,
                "classFiles", classFiles)));
    }

    public static RunState read(File file) {
        if (!file.isFile()) {
            throw new GradleException("The test gate has no " + file + ". Did a task of it fail or not run?");
        }
        Map<?, ?> json = Json.read(file);
        return new RunState((String) json.get("id"), byTask(json.get("testTasks")), byTask(json.get("candidates")),
                byTask(json.get("classFiles")));
    }

    /** Whether a test task looks for tests in the class. */
    public boolean hasCandidate(String className) {
        String classFile = className.replace('.', '/') + ".class";
        return candidates.values().stream()
                .anyMatch(classFiles -> classFiles instanceof Collection<?> all && all.contains(classFile));
    }

    private static Map<String, Object> byTask(Object value) {
        Map<String, Object> result = new TreeMap<>();
        if (value instanceof Map<?, ?> tasks) {
            tasks.forEach((task, setup) -> result.put((String) task, setup));
        }
        return result;
    }

    /**
     * Called directly before the tests and directly after them: an action can have changed the task since the engine
     * was told about it, and a task of the build or a test can have changed a file on the class path.
     *
     * @param planned tells which of the class files the test gate left in the task
     */
    void requireSameSetup(Test test, File projectDir, TestClassPaths classPaths, Digests digests,
            Set<String> compared, Predicate<String> planned) {
        String path = test.getPath();
        requireSameSettings(test, projectDir, compared);
        Map<?, ?> before = testTasks.get(path) instanceof Map<?, ?> setup ? setup : Map.of();

        SortedSet<String> expected = new TreeSet<>(strings(candidates.get(path)));
        expected.removeIf(planned.negate());
        SortedSet<String> actual =
                TestSetup.candidates(test.getTestClassesDirs().getFiles(), test.getCandidateClassFiles().getFiles());
        // A test may write class files. No pattern can have hidden a file that was not there, so they do not count.
        actual.retainAll(new HashSet<>(strings(classFiles.get(path))));
        if (!actual.equals(expected)) {
            List<String> changes = new ArrayList<>();
            expected.stream().filter(name -> !actual.contains(name)).forEach(name -> changes.add(name + " is gone"));
            actual.stream().filter(name -> !expected.contains(name)).forEach(name -> changes.add(name + " is new"));
            throw new GradleException("The classes that " + path + " looks at changed while the build ran: "
                    + String.join(", ", changes) + "." + ADVICE + " That goes for an include or exclude, too. And no "
                    + "task may delete class files of the tests while they run.");
        }

        List<String> planClasspath = strings(before.get("classpath"));
        List<String> classpath = classPaths.entries(test.getClasspath().getFiles(), path, digests);
        if (!planClasspath.equals(classpath)) {
            List<String> changes = new ArrayList<>();
            Set<String> names = new TreeSet<>();
            for (String entry : classpath) {
                if (!planClasspath.contains(entry) && names.add(TestClassPaths.name(entry))) {
                    changes.add(TestClassPaths.name(entry) + " is new or has other content");
                }
            }
            for (String entry : planClasspath) {
                if (!classpath.contains(entry) && names.add(TestClassPaths.name(entry))) {
                    changes.add(TestClassPaths.name(entry) + " is gone");
                }
            }
            throw new GradleException("The class path of " + path + " changed while the build ran: "
                    + (changes.isEmpty() ? "its order is different" : String.join(", ", changes)) + "." + ADVICE
                    + " A task that writes a file of the class path must run before the plan: say that it builds the "
                    + "file (builtBy), or let testGatePlan and testGatePrepareRecording depend on it. Tests may write "
                    + "into the class and resource directories of the project, but not into another directory on "
                    + "their class path: let them write below the build directory instead.");
        }
    }

    /**
     * The part of {@link #requireSameSetup} that needs no file of the class path. A task also calls it when Gradle
     * asks its conditions: a task that the plan gives nothing to do never reaches its tests, and the plan may have
     * been wrong about it.
     */
    private void requireSameSettings(Test test, File projectDir, Set<String> compared) {
        String path = test.getPath();
        TestChecks.check(test);
        Map<?, ?> before = testTasks.get(path) instanceof Map<?, ?> setup ? setup : Map.of();
        Map<?, ?> planDiscovery = before.get("discovery") instanceof Map<?, ?> settings ? settings : Map.of();
        Map<String, String> discovery = TestSetup.discovery(test, projectDir, compared);
        if (discovery.equals(planDiscovery)) {
            return;
        }
        SortedSet<String> names = new TreeSet<>(discovery.keySet());
        planDiscovery.keySet().forEach(name -> names.add((String) name));
        List<String> changes = new ArrayList<>();
        for (String name : names) {
            if (!Objects.equals(planDiscovery.get(name), discovery.get(name))) {
                changes.add(name + " was " + shown(planDiscovery.get(name)) + " and is " + shown(discovery.get(name)));
            }
        }
        throw new GradleException("The filters or the options of " + path + " changed while the build ran: "
                + String.join("; ", changes) + "." + ADVICE + (names.contains(JunitOptions.NAME)
                        && !Objects.equals(planDiscovery.get(JunitOptions.NAME), discovery.get(JunitOptions.NAME))
                        ? " A task that writes an argument file of the tests must run before testGatePlan and "
                                + "testGatePrepareRecording: let them depend on it." : ""));
    }

    private static String shown(Object value) {
        return value == null ? "not set" : String.valueOf(value);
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
