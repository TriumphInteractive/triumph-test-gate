package com.triumphinteractive.testgate.core.coverage;

import java.util.Collection;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The results of one top-level test class, including its nested classes and what it ran of other classes.
 *
 * @param tests   number of reported invocations, including skipped ones
 * @param skipped number of skipped invocations
 * @param failed  number of invocations with a failure or an error, and of errors reported outside of a test
 * @param methods number of executed invocations by reported class, which can be a nested one, and by test name. Names are
 *                kept as they are, except that an identity hash code becomes {@code #}: {@code p.Row@1fa3c} is
 *                {@code p.Row#}
 * @param skippedMethods number of skipped invocations, in the same form
 */
public record TestCounts(int tests, int skipped, int failed, SortedMap<String, SortedMap<String, Integer>> methods,
        SortedMap<String, SortedMap<String, Integer>> skippedMethods) {

    /** The counts of one class in several tasks, taken together. */
    public static TestCounts sum(Collection<TestCounts> counts) {
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>();
        SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>();
        int tests = 0;
        int skipped = 0;
        int failed = 0;
        for (TestCounts one : counts) {
            tests = Math.addExact(tests, one.tests());
            skipped = Math.addExact(skipped, one.skipped());
            failed = Math.addExact(failed, one.failed());
            add(methods, one.methods());
            add(skippedMethods, one.skippedMethods());
        }
        return new TestCounts(tests, skipped, failed, methods, skippedMethods);
    }

    private static void add(SortedMap<String, SortedMap<String, Integer>> sum,
            SortedMap<String, SortedMap<String, Integer>> more) {
        more.forEach((reportedClass, names) -> names.forEach((name, count) -> sum.computeIfAbsent(reportedClass,
                unused -> new TreeMap<>()).merge(name, count, Integer::sum)));
    }
}
