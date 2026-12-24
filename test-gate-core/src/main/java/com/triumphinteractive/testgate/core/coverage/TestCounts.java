package com.triumphinteractive.testgate.core.coverage;

import java.util.SortedMap;

/**
 * Counts from the JUnit XML report of one test class.
 *
 * @param methods invocations per test name, after digit runs and {@code @<hex>} were replaced by {@code #}
 */
public record TestCounts(int tests, int skipped, int failed, SortedMap<String, Integer> methods) {
}
