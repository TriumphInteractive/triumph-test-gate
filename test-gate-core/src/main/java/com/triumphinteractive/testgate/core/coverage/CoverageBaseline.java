package com.triumphinteractive.testgate.core.coverage;

import java.util.SortedMap;
import java.util.SortedSet;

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
 */
public record CoverageBaseline(
        String commitSha,
        SortedMap<String, String> toolchain,
        SortedMap<String, SortedSet<String>> bootMethods,
        SortedSet<String> initialized,
        SortedMap<String, SortedSet<String>> testCoverage,
        SortedSet<String> contextTests,
        SortedMap<String, SortedMap<String, TestCounts>> inventory,
        SortedMap<String, TestTaskSetup> testTasks) {

    public static final int SCHEMA_VERSION = 1;
    public static final String ALL_METHODS = "*";
}
