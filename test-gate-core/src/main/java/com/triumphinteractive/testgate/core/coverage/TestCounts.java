package com.triumphinteractive.testgate.core.coverage;

import java.util.SortedMap;

/**
 * Counts from the JUnit XML reports of one top-level test class, including its nested classes.
 *
 * @param tests   number of reported invocations, including skipped ones
 * @param skipped number of skipped invocations
 * @param failed  number of invocations with a failure or an error, and of errors reported outside of a test
 * @param methods invocations per test name; digit runs and {@code @<hex>} in names are replaced by {@code #}, so that
 *                the invocations of a parameterized test share an entry and names stay the same between runs
 */
public record TestCounts(int tests, int skipped, int failed, SortedMap<String, Integer> methods) {
}
