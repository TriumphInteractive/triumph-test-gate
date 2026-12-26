package com.triumphinteractive.testgate.core.coverage;

import java.util.SortedMap;

/**
 * The results of one top-level test class, including its nested classes and what it ran of other classes.
 *
 * @param tests   number of reported invocations, including skipped ones
 * @param skipped number of skipped invocations
 * @param failed  number of invocations with a failure or an error, and of errors reported outside of a test
 * @param methods executed invocations by reported class and method descriptor or feature name, regardless of display
 * @param skippedMethods skipped invocations by the same keys
 */
public record TestCounts(int tests, int skipped, int failed, SortedMap<String, SortedMap<String, Integer>> methods,
        SortedMap<String, SortedMap<String, Integer>> skippedMethods) {
}
