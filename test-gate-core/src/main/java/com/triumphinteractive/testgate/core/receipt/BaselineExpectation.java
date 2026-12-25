package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import java.util.Collection;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What the baseline lets a run expect of a test class.
 *
 * <p>That is what the baseline counted for the class, except for a nested class that several test classes run because
 * they inherit it. A report does not say which of them ran a test of it, so each has the counts of all of them
 * together ({@link ReportOwners}), and these classes are selected together. The sum of a run can therefore be compared
 * with the sum of the baseline, as long as the same classes run the nested class. If they do not, the sum is scaled:
 * <ul>
 *   <li>A class of the baseline that does not run the nested class any more, because it was deleted, moved to another
 *       task, or does not inherit it any more, takes its share with it. The share is exact if all classes run the same
 *       tests of the nested class, which is the normal case; else it is rounded down, and the result says so.
 *   <li>A new class adds nothing to what has to run. It has the expectation of the others, also if the baseline does
 *       not know it.
 *   <li>A test of the nested class that the baseline skipped for every class, and ran for none, may be skipped by a
 *       new class too. Any other additional skip counts as one of a class of the baseline.
 * </ul>
 */
final class BaselineExpectation {

    /**
     * @param counts  executed invocations as the least that has to run, skipped invocations as the most that may be
     *                skipped
     * @param scaled  nested classes whose counts are those of fewer classes than in the baseline
     * @param inexact those of {@code scaled} whose counts do not divide evenly among the classes of the baseline
     */
    record Expected(TestCounts counts, SortedSet<String> scaled, SortedSet<String> inexact) {
    }

    private final SortedMap<String, SortedMap<String, TestCounts>> inventory;
    private final ReportOwners owners;

    BaselineExpectation(SortedMap<String, SortedMap<String, TestCounts>> inventory, ReportOwners owners) {
        this.inventory = inventory;
        this.owners = owners;
    }

    /**
     * @param baselineTask a test task of the baseline
     * @param tasks        the test tasks of the run whose results are compared with it
     * @param now          what these tasks have of the test class
     * @return {@code null} if the baseline of the task says nothing about the test class
     */
    Expected of(String baselineTask, Collection<String> tasks, String test, TestCounts now) {
        SortedMap<String, TestCounts> recorded = inventory.get(baselineTask);
        TestCounts raw = recorded.get(test);
        SortedSet<String> nested = new TreeSet<>(now.methods().keySet());
        nested.addAll(now.skippedMethods().keySet());
        if (raw != null) {
            nested.addAll(raw.methods().keySet());
            nested.addAll(raw.skippedMethods().keySet());
        }
        nested.removeIf(reportedClass -> ReportOwners.topLevel(reportedClass).equals(reportedClass));
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>(raw == null ? new TreeMap<>()
                : raw.methods());
        SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>(raw == null ? new TreeMap<>()
                : raw.skippedMethods());
        int tests = raw == null ? 0 : raw.tests();
        int skipped = raw == null ? 0 : raw.skipped();
        boolean known = raw != null;
        SortedSet<String> scaled = new TreeSet<>();
        SortedSet<String> inexact = new TreeSet<>();
        for (String reportedClass : nested) {
            SortedSet<String> before = new TreeSet<>();
            recorded.forEach((other, counts) -> {
                if (counts.methods().containsKey(reportedClass) || counts.skippedMethods().containsKey(reportedClass)) {
                    before.add(other);
                }
            });
            if (before.isEmpty()) {
                continue;
            }
            known = true;
            SortedSet<String> current = new TreeSet<>();
            tasks.forEach(task -> current.addAll(owners.of(task, reportedClass)));
            // A class that does not run the nested class any more should still show its own share.
            int kept = current.contains(test) ? (int) before.stream().filter(current::contains).count() : 1;
            int all = before.size();
            SortedMap<String, Integer> executed = part(recorded.get(before.first()).methods(), reportedClass);
            SortedMap<String, Integer> skips = part(recorded.get(before.first()).skippedMethods(), reportedClass);
            if (raw != null) {
                tests -= sum(part(raw.methods(), reportedClass)) + sum(part(raw.skippedMethods(), reportedClass));
                skipped -= sum(part(raw.skippedMethods(), reportedClass));
            }
            tests += (sum(executed) + sum(skips)) * kept / all;
            skipped += sum(skips) * kept / all;
            if (kept < all) {
                scaled.add(reportedClass);
                if (executed.values().stream().anyMatch(count -> count * kept % all != 0)) {
                    inexact.add(reportedClass);
                }
            }
            SortedMap<String, Integer> least = new TreeMap<>();
            executed.forEach((name, count) -> least.put(name, count * kept / all));
            SortedMap<String, Integer> most = new TreeMap<>();
            skips.forEach((name, count) -> most.put(name, executed.containsKey(name) ? count
                    : Math.max(count, (count * current.size() + all - 1) / all)));
            replace(methods, reportedClass, least);
            replace(skippedMethods, reportedClass, most);
        }
        return known ? new Expected(new TestCounts(tests, skipped, raw == null ? 0 : raw.failed(), methods,
                skippedMethods), scaled, inexact) : null;
    }

    private static void replace(SortedMap<String, SortedMap<String, Integer>> methods, String reportedClass,
            SortedMap<String, Integer> counts) {
        if (counts.isEmpty()) {
            methods.remove(reportedClass);
        } else {
            methods.put(reportedClass, counts);
        }
    }

    private static SortedMap<String, Integer> part(SortedMap<String, SortedMap<String, Integer>> methods,
            String reportedClass) {
        return methods.getOrDefault(reportedClass, new TreeMap<>());
    }

    private static int sum(SortedMap<String, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }
}
