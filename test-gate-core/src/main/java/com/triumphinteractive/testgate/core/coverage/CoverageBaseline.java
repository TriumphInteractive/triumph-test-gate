package com.triumphinteractive.testgate.core.coverage;

import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Merged result of one complete recording run.
 *
 * @param commitSha    commit that was recorded; selection always diffs against this commit
 * @param toolchain    fingerprint of the recording toolchain
 * @param bootMethods  class internal name to the methods ({@code name + descriptor}) that ran while a shared context
 *                     booted or helped compute a result that a framework keeps; {@link #ALL_METHODS} if unknown
 * @param initialized  internal names of the classes whose static initializer ran at any time of the recording
 * @param testCoverage top-level test class name to the internal names of the project classes that ran
 * @param contextTests tests that used a shared application context
 * @param compilingTests tests that compiled another version of a project class at run time, or ran one. Nothing says
 *                     what such a version depends on
 * @param inventory    test task path to test class to its counts
 * @param testTasks    test task path to its setup while it was recorded
 * @param sourceFiles  repository-relative path of each file in the source and resource directories while it was
 *                     recorded, to its content as {@code FileContent.recorded} names it: a digest of its bytes,
 *                     or, for a text file that was what a checkout writes, a digest of its bytes with line feeds,
 *                     a blank, and its line ending ({@code lf} or {@code crlf}). The digest is the SHA-256, or a
 *                     keyed digest of it if the baseline is sealed with a key. A later plan compares the files on
 *                     disk with this
 * @param taskBoot     test task path to its part of {@code bootMethods}, for every task with a test JVM in the
 *                     recording. The file has only this. Each test task has JVMs of its own, so what ran at the start
 *                     of a context in one of them has no effect on the tests of another
 */
public record CoverageBaseline(
        String commitSha,
        SortedMap<String, String> toolchain,
        SortedMap<String, SortedSet<String>> bootMethods,
        SortedSet<String> initialized,
        SortedMap<String, SortedSet<String>> testCoverage,
        SortedSet<String> contextTests,
        SortedSet<String> compilingTests,
        SortedMap<String, SortedMap<String, TestCounts>> inventory,
        SortedMap<String, TestTaskSetup> testTasks,
        SortedMap<String, String> sourceFiles,
        SortedMap<String, SortedMap<String, SortedSet<String>>> taskBoot) {

    public static final int SCHEMA_VERSION = 4;
    public static final String ALL_METHODS = "*";

    /**
     * A recording that does not say what was in the source directories, nor in which task something ran at boot. No
     * test compiled a version of a project class.
     */
    public CoverageBaseline(
            String commitSha,
            SortedMap<String, String> toolchain,
            SortedMap<String, SortedSet<String>> bootMethods,
            SortedSet<String> initialized,
            SortedMap<String, SortedSet<String>> testCoverage,
            SortedSet<String> contextTests,
            SortedMap<String, SortedMap<String, TestCounts>> inventory,
            SortedMap<String, TestTaskSetup> testTasks) {
        this(commitSha, toolchain, bootMethods, initialized, testCoverage, contextTests, new TreeSet<>(), inventory,
                testTasks, new TreeMap<>(), everywhere(inventory.keySet(), bootMethods));
    }

    private static SortedMap<String, SortedMap<String, SortedSet<String>>> everywhere(Set<String> tasks,
            SortedMap<String, SortedSet<String>> bootMethods) {
        SortedMap<String, SortedMap<String, SortedSet<String>>> result = new TreeMap<>();
        tasks.forEach(task -> result.put(task, bootMethods));
        return result;
    }

    /** What ran at boot in any of the tasks. */
    static SortedMap<String, SortedSet<String>> union(
            SortedMap<String, SortedMap<String, SortedSet<String>>> taskBoot) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        taskBoot.values().forEach(boot -> boot.forEach((name, methods) ->
                result.computeIfAbsent(name, key -> new TreeSet<>()).addAll(methods)));
        return result;
    }

    /**
     * What the parts of a split recording have together, with the task in every key that has it in a recording in one
     * build.
     *
     * @param parts recordings that agree on the commit, the toolchain, the setups, and the files, and of which no two
     *              have a result of the same test class of a task
     */
    public static CoverageBaseline unite(List<CoverageBaseline> parts) {
        SortedMap<String, SortedMap<String, SortedSet<String>>> boot = new TreeMap<>();
        SortedSet<String> initialized = new TreeSet<>();
        SortedMap<String, SortedSet<String>> coverage = new TreeMap<>();
        SortedSet<String> contextTests = new TreeSet<>();
        SortedSet<String> compilingTests = new TreeSet<>();
        SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
        for (CoverageBaseline part : parts) {
            part.taskBoot.forEach((task, classes) -> {
                SortedMap<String, SortedSet<String>> ofTask = boot.computeIfAbsent(task, key -> new TreeMap<>());
                classes.forEach((name, methods) ->
                        ofTask.computeIfAbsent(name, key -> new TreeSet<>()).addAll(methods));
            });
            initialized.addAll(part.initialized);
            part.testCoverage.forEach((test, classes) ->
                    coverage.computeIfAbsent(test, key -> new TreeSet<>()).addAll(classes));
            contextTests.addAll(part.contextTests);
            compilingTests.addAll(part.compilingTests);
            part.inventory.forEach((task, tests) -> {
                SortedMap<String, TestCounts> ofTask = inventory.computeIfAbsent(task, key -> new TreeMap<>());
                tests.forEach((test, counts) -> {
                    if (ofTask.put(test, counts) != null) {
                        throw new IllegalArgumentException("Two parts have a result of " + test + " in " + task);
                    }
                });
            });
        }
        CoverageBaseline first = parts.getFirst();
        return new CoverageBaseline(first.commitSha, first.toolchain, union(boot), initialized, coverage, contextTests,
                compilingTests, inventory, first.testTasks, first.sourceFiles, boot);
    }

    public CoverageBaseline withSourceFiles(SortedMap<String, String> files) {
        return new CoverageBaseline(commitSha, toolchain, bootMethods, initialized, testCoverage, contextTests,
                compilingTests, inventory, testTasks, new TreeMap<>(files), taskBoot);
    }
}
