package com.triumphinteractive.testgate.core.coverage;

import java.util.SortedMap;

/**
 * Counts from the JUnit XML reports of one top-level test class, including its nested classes.
 *
 * @param tests   number of reported invocations, including skipped ones
 * @param skipped number of skipped invocations
 * @param failed  number of invocations with a failure or an error, and of errors reported outside of a test
 * @param methods number of executed invocations per test name. Names are kept as they are, except that {@code @<hex>}
 *                (an identity hash code) and an invocation index at the end, {@code [3]} or {@code [x: 1, #3]}, become {@code #}
 * @param skippedMethods number of skipped invocations per test name
 */
public record TestCounts(int tests, int skipped, int failed, SortedMap<String, Integer> methods,
        SortedMap<String, Integer> skippedMethods) {
}
