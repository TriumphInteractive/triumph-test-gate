package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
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
 * @param part       what this build has of a split recording or of a gate run in parts, as the engine read it from the
 *                   part file, or {@code null} for a run in one build
 */
public record RunState(String id, Map<String, Object> testTasks, Map<String, Object> candidates,
        Map<String, Object> classFiles, Map<?, ?> part) {

    private static final String ADVICE = " The test gate reads this before the tests start. Set it while the build is "
            + "configured, not in doFirst or in another task action.";

    /** For a message: whatever writes a file that decides about the tests must run before each of these. */
    static final String READERS = "testGatePlan, testGatePrepareRecording, testGatePreparePart, testGateListTests, and "
            + "testGateMergeParts";

    /** The id gets the form by which the engine knows a part. What the tests leave has it, too. */
    public RunState asPart() {
        return new RunState("part-" + id, testTasks, candidates, classFiles, part);
    }

    /** @param given what this build has, as the engine read it from the part file */
    public RunState having(Map<?, ?> given) {
        return new RunState(id, testTasks, candidates, classFiles, given);
    }

    /** Writes what the whole run goes by from now on. */
    public void write(File file, CurrentBuild build) {
        Map<String, Object> json = new TreeMap<>(Map.of("id", id, "testTasks", testTasks, "candidates", candidates,
                "classFiles", classFiles));
        if (part != null) {
            json.put("part", part);
        }
        String text = Json.text(json);
        Json.writeText(file.toPath(), text);
        build.prepared(CurrentBuild.Prepared.STATE, text);
    }

    /** Reads what {@link #write} wrote in this build, and nothing else. */
    public static RunState read(File file, CurrentBuild build) {
        if (!file.isFile()) {
            throw new GradleException("The test gate has no " + file + ". Did a task of it fail or not run?");
        }
        String text = Json.readText(file);
        build.requirePrepared(CurrentBuild.Prepared.STATE, file, text);
        return parse(file, text);
    }

    static RunState parse(File file, String text) {
        Map<?, ?> json = Json.parse(file, text);
        if (json.containsKey("part") && !(json.get("part") instanceof Map<?, ?>)) {
            throw new GradleException("The part in " + file + " is not a JSON object.");
        }
        return new RunState((String) json.get("id"), byTask(json.get("testTasks")), byTask(json.get("candidates")),
                byTask(json.get("classFiles")), (Map<?, ?>) json.get("part"));
    }

    /** What this part has of a test task. */
    AssignedTests assigned(String path) {
        if (!(part != null && part.get("tests") instanceof Map<?, ?> tasks
                && tasks.get(path) instanceof Map<?, ?> task && task.get("all") instanceof Boolean all
                && task.get("given") instanceof Collection<?> given
                && task.get("others") instanceof Collection<?> others)) {
            throw new GradleException("The state of the run does not say what this part has of " + path + ".");
        }
        return new AssignedTests(all, Set.copyOf(strings(given)), Set.copyOf(strings(others)),
                Boolean.TRUE.equals(part.get("exact")));
    }

    /** The part as a request for the engine has it. */
    public Map<String, Object> partRequest() {
        return new TreeMap<>(Map.of("recordingId", String.valueOf(part.get("recordingId")), "tests", partTests()));
    }

    /** Test task to its classes in this part, or to {@code "*"}. */
    public Map<String, Object> partTests() {
        Map<String, Object> tests = new TreeMap<>();
        for (String path : testTasks.keySet()) {
            AssignedTests assigned = assigned(path);
            if (!assigned.nothingToRun()) {
                tests.put(path, assigned.full() ? "*" : new TreeSet<>(assigned.given()));
            }
        }
        return tests;
    }

    /** The class files that were in the class directories of a test task. */
    Set<String> classFilesOf(String path) {
        return new HashSet<>(strings(classFiles.get(path)));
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
                    + "file (builtBy), or let the tasks that describe the tests depend on it: " + READERS + ". Tests "
                    + "may write into the class and resource directories of the project, but not into another "
                    + "directory on their class path: let them write below the build directory instead.");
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
                        ? " A task that writes an argument file of the tests must run before the tasks that describe "
                                + "the tests: let " + READERS + " depend on it." : ""));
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
        RunFiles.write(marker, out -> out.write(id));
    }
}
