package com.triumphinteractive.testgate.core.coverage;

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
 *                     booted; {@link #ALL_METHODS} if they could not be determined
 * @param initialized  internal names of the classes whose static initializer ran at any time of the recording
 * @param testCoverage top-level test class name to the internal names of the project classes that ran
 * @param contextTests tests that used a shared application context
 * @param inventory    test task path to test class to its counts
 * @param testTasks    test task path to its setup while it was recorded
 * @param sourceFiles  repository-relative path of each file in the source and resource directories while it was
 *                     recorded, to a digest of its bytes: the SHA-256, or a keyed digest of it if the baseline is
 *                     sealed with a key. A later plan compares the files on disk with this
 * @param filesNotFromCheckout those of {@code sourceFiles} whose bytes were not what a checkout of the commit writes:
 *                     Git ignores the file, it belongs to a repository inside this one, or its line endings were
 *                     other ones. Such a file is the same only with the same bytes
 */
public record CoverageBaseline(
        String commitSha,
        SortedMap<String, String> toolchain,
        SortedMap<String, SortedSet<String>> bootMethods,
        SortedSet<String> initialized,
        SortedMap<String, SortedSet<String>> testCoverage,
        SortedSet<String> contextTests,
        SortedMap<String, SortedMap<String, TestCounts>> inventory,
        SortedMap<String, TestTaskSetup> testTasks,
        SortedMap<String, String> sourceFiles,
        SortedSet<String> filesNotFromCheckout) {

    public static final int SCHEMA_VERSION = 1;
    public static final String ALL_METHODS = "*";

    /** A recording that does not say what was in the source directories. */
    public CoverageBaseline(
            String commitSha,
            SortedMap<String, String> toolchain,
            SortedMap<String, SortedSet<String>> bootMethods,
            SortedSet<String> initialized,
            SortedMap<String, SortedSet<String>> testCoverage,
            SortedSet<String> contextTests,
            SortedMap<String, SortedMap<String, TestCounts>> inventory,
            SortedMap<String, TestTaskSetup> testTasks) {
        this(commitSha, toolchain, bootMethods, initialized, testCoverage, contextTests, inventory, testTasks,
                new TreeMap<>(), new TreeSet<>());
    }

    public CoverageBaseline withSourceFiles(SortedMap<String, String> files, SortedSet<String> notFromCheckout) {
        return new CoverageBaseline(commitSha, toolchain, bootMethods, initialized, testCoverage, contextTests,
                inventory, testTasks, new TreeMap<>(files), new TreeSet<>(notFromCheckout));
    }
}
