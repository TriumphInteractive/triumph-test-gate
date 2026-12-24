package com.triumphinteractive.testgate.core.coverage;

/** Counts from the JUnit XML report of one test class. */
public record TestCounts(int tests, int skipped, int failed) {
}
