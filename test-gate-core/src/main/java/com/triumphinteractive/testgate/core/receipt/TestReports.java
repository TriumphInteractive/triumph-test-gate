package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import java.util.SortedMap;
import java.util.SortedSet;

/** Results of one test task, by top-level test class. */
public record TestReports(SortedMap<String, TestCounts> counts, SortedSet<String> failed) {
}
