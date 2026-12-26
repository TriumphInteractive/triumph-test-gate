package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What the tests of the baseline still owe to this run, over all test tasks.
 *
 * <p>The unit is one test of one test class: the class that ran it, the class that the report names, and the name. For
 * each unit the baseline says how often each task executed it. An execution that is missing in its task has to be found
 * in the results of the same class in some task, a new one too, and each execution counts once. A class that hands its
 * tests down, because it became abstract, owes them until the classes that inherit them execute them. A renamed class
 * owes what it owed under its old name.
 *
 * <p>Only an edit that the plan names excuses a missing execution, and only if it can have removed that test: a test
 * that the sources still have was not removed. No edit excuses a skip in the place of an execution.
 */
final class BaselineAccount {

    /** Gradle reports an invocation of a parameterized test without its method. */
    private static final Pattern UNNAMED = Pattern.compile("^\\[[0-9]+\\]");

    /** One test of a test class: the class that the report names, and the name. */
    private record Unit(String reportedClass, String name) implements Comparable<Unit> {

        int executed(TestCounts counts) {
            return counts == null ? 0 : count(counts.methods());
        }

        int skipped(TestCounts counts) {
            return counts == null ? 0 : count(counts.skippedMethods());
        }

        private int count(SortedMap<String, SortedMap<String, Integer>> methods) {
            return methods.getOrDefault(reportedClass, new TreeMap<>()).getOrDefault(name, 0);
        }

        @Override
        public int compareTo(Unit other) {
            int byClass = reportedClass.compareTo(other.reportedClass);
            return byClass != 0 ? byClass : name.compareTo(other.name);
        }
    }

    /**
     * The two sides for one test class.
     *
     * @param owed what the baseline counted, by task, without the tasks in which the plan left the class out
     * @param now  what this run counted, by task
     */
    private record Sides(SortedMap<String, TestCounts> owed, SortedMap<String, TestCounts> now) {
    }

    private interface Count {
        int of(TestCounts counts);
    }

    private final RunInput input;
    private final Selection selection;
    private final HeadTests head;
    private final SortedMap<String, String> renamed;
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory;
    private final SortedMap<String, SortedMap<String, TestCounts>> reports;
    private final Map<String, Sides> sides = new HashMap<>();
    private final List<Reason> problems = new ArrayList<>();
    private final SortedSet<String> notices = new TreeSet<>();
    /** Empty if no test of the baseline is missing; {@code null} until it is needed. */
    private Optional<String> lostTest;

    BaselineAccount(RunInput input) {
        this.input = input;
        this.selection = input.plan().selection();
        this.reports = input.reports();
        this.head = new HeadTests(input.head());
        SortedMap<String, SortedMap<String, TestCounts>> recorded = input.baseline() == null ? new TreeMap<>()
                : input.baseline().inventory();
        this.renamed = selection.baseCommit() == null ? new TreeMap<>()
                : RenamedClasses.find(recorded, head, input.head().classes().values(), selection.changedFiles());
        this.inventory = RenamedClasses.apply(renamed, recorded);
        renamed.forEach((old, name) -> notices.add(name + " has every test method of " + old + ", which is gone, so "
                + "it is compared with what the baseline has of " + old + "."));
    }

    List<Reason> problems() {
        return problems;
    }

    SortedSet<String> notices() {
        return notices;
    }

    /** Whether the baseline has results of the class in some task, also under its old name. */
    boolean knows(String test) {
        return inventory.values().stream().anyMatch(tests -> tests.containsKey(test));
    }

    boolean knows(String task, String test) {
        return inventory.getOrDefault(task, new TreeMap<>()).containsKey(test);
    }

    /**
     * Why a selected class without a result in its task is a problem. It is none if the class ran in other tasks and
     * nothing that this task ran of it is missing: then a notice says so.
     *
     * @return the end of a message, or {@code null} if the missing result is no problem
     */
    String missingResult(String task, String test) {
        if (!knows(test)) {
            return "";
        }
        if (current(test).isEmpty()) {
            return withoutAnyResult(test);
        }
        String start = edited(test) ? " The plan names an edit of its sources, which explains a class whose tests run "
                + "in another test task now. But " : " Other test tasks have results of it, but ";
        Sides of = sides(test);
        TestCounts before = inventory.getOrDefault(task, new TreeMap<>()).get(test);
        if (before == null) {
            return "";
        }
        boolean excused = false;
        for (Unit unit : executedUnits(List.of(before))) {
            if (missing(of, unit::executed) > 0) {
                if (!excused(test, unit, false)) {
                    return start + named(test, unit) + " ran '" + unit.name() + "' " + sum(current(test), unit::executed)
                            + " times in the other tasks, and " + sum(of.owed().values(), unit::executed)
                            + " times in the baseline." + stillThere(test, unit) + withoutComparison();
                }
                excused = true;
            }
        }
        if (!edited(test) && missing(of, TestCounts::tests) > 0) {
            return start + test + " ran " + sum(current(test), TestCounts::tests) + " tests in the other tasks, and "
                    + sum(of.owed().values(), TestCounts::tests) + " in the baseline." + withoutComparison();
        }
        notices.add(test + " did not run in " + task + ", where it ran in the baseline. The other test tasks ran every "
                + "test that the baseline has of it" + (excused ? " and that its sources still have." : "."));
        return null;
    }

    private String withoutAnyResult(String test) {
        if (selection.baseCommit() == null) {
            return withoutComparison();
        }
        if (!head.isTest(test)) {
            if (TestFamily.leftTestsBehind(test, input.head())) {
                return " It still has tests, or a base class from a library that can have some, and no test class runs "
                        + "them: the class cannot run on its own, for example because it is abstract, and no test "
                        + "class extends it. Add a subclass, or delete the class or its tests.";
            }
            return " The baseline has results of it, the graph finds no test in it, and the plan names no edit of "
                    + "its sources that explains a class without tests. If the graph found its tests before, restore "
                    + "them or delete the class; if another test engine runs it, it has to run.";
        }
        return !edited(test) ? "" : " The plan names an edit of its sources, which explains a class whose tests run in "
                + "another test task now. But no other task has a result of it.";
    }

    /** Compares all results. Selected classes without a result in their task are left to {@link #missingResult}. */
    void compare() {
        if (input.baseline() == null) {
            return;
        }
        SortedSet<String> tests = new TreeSet<>();
        inventory.values().forEach(ofTask -> tests.addAll(ofTask.keySet()));
        reports.values().forEach(ofTask -> tests.addAll(ofTask.keySet()));
        for (String test : tests) {
            Sides of = sides(test);
            SortedSet<Unit> newSkips = compareSkips(test, of);
            compareExecutions(test, of, newSkips);
            compareHandedDown(test);
        }
    }

    /**
     * Skips are new if they stand in the place of an execution, wherever they turn up, or if a task skips more of a
     * test than before. Three kinds take nothing away: a skip that came along from another task, one of a test that
     * never ran and that another task runs too now, and, while every execution is still there, one in a task that the
     * baseline does not know.
     *
     * @return the tests with a new skip
     */
    private SortedSet<Unit> compareSkips(String test, Sides of) {
        SortedSet<Unit> newSkips = new TreeSet<>();
        for (Unit unit : units(of.now().values(), TestCounts::skippedMethods)) {
            SortedMap<String, Integer> more = new TreeMap<>();
            of.now().forEach((task, counts) -> {
                int skips = unit.skipped(counts) - unit.skipped(recorded(task, test));
                if (skips > 0) {
                    more.put(task, skips);
                }
            });
            if (more.isEmpty()) {
                continue;
            }
            List<TestCounts> everywhere = inventory.values().stream().map(tests -> tests.get(test))
                    .filter(Objects::nonNull).toList();
            boolean ranBefore = sum(everywhere, unit::executed) > 0;
            boolean known = ranBefore || sum(everywhere, unit::skipped) > 0;
            if (missing(of, unit::executed) == 0) {
                more.keySet().removeIf(task -> known && unit.skipped(recorded(task, test)) == 0
                        && (!ranBefore || !inventory.containsKey(task)));
                int cameAlong = of.owed().entrySet().stream().mapToInt(place -> Math.max(0,
                        unit.skipped(place.getValue()) - unit.skipped(of.now().get(place.getKey())))).sum();
                if (more.values().stream().mapToInt(Integer::intValue).sum() <= cameAlong) {
                    continue;
                }
            }
            if (!known && wasHandedDownDisabled(test, unit)) {
                continue;
            }
            for (String task : more.keySet()) {
                String skip = named(test, unit) + " skipped '" + unit.name() + "' " + unit.skipped(of.now().get(task))
                        + " times in " + task;
                int then = unit.skipped(recorded(task, test));
                if (known) {
                    problem("NEW_SKIP", test, skip + ", and " + then + " times in the baseline.");
                    newSkips.add(unit);
                } else if (lostTest().isEmpty()) {
                    notices.add(skip + ". The baseline does not know this test, and every test that it knows is still "
                            + "there, so the skip takes nothing away.");
                } else {
                    problem("NEW_SKIP", test, skip + ", and " + then + " times in the baseline. The baseline does not "
                            + "know this test, but " + lostTest().get() + ", so the skipped test may stand in for it.");
                }
            }
        }
        return newSkips;
    }

    /**
     * Counts are compared per reported class and name. Gradle reports an invocation of a parameterized test as
     * {@code [1] value}, without its method, so methods with equal indexes and values share a count. The sum still
     * shows a missing invocation unless a new one with the same value takes its place, which needs an edit of the
     * test; then the result has a notice.
     */
    private void compareExecutions(String test, Sides of, SortedSet<Unit> newSkips) {
        boolean ran = !current(test).isEmpty();
        boolean edited = edited(test);
        of.owed().forEach((task, before) -> {
            TestCounts now = of.now().get(task);
            if (now == null && (selection.expects(task, test) || !ran && expectedAnywhere(test))) {
                return;
            }
            if (now == null && !ran) {
                problem("FEWER_TESTS", test, test + " ran " + before.tests() + " tests in " + task
                        + " in the baseline, and this run has no result of it." + withoutComparison());
                return;
            }
            String where = now == null ? "in the other tasks" : "in " + task;
            String origin = now == null ? "in the baseline of " + task + ", which does not have the class any more."
                    : "in the baseline.";
            for (Unit unit : executedUnits(List.of(before))) {
                if (unit.executed(now) < unit.executed(before) && missing(of, unit::executed) > 0
                        && !excused(test, unit, true) && !(edited && newSkips.contains(unit))) {
                    problem("FEWER_TESTS", test, named(test, unit) + " ran '" + unit.name() + "' "
                            + (now == null ? sum(current(test), unit::executed) : unit.executed(now)) + " times "
                            + where + ", and " + unit.executed(before) + " times " + origin + stillThere(test, unit)
                            + withoutComparison());
                }
            }
            if (edited) {
                return;
            }
            int tests = now == null ? sum(current(test), TestCounts::tests) : now.tests();
            if (tests < before.tests() && missing(of, TestCounts::tests) > 0) {
                problem("FEWER_TESTS", test, test + " ran " + tests + " tests " + where + ", and " + before.tests()
                        + " " + origin + withoutComparison());
            }
            if (sourceChanged(test) && executedUnits(List.of(before)).stream()
                    .anyMatch(unit -> UNNAMED.matcher(unit.name()).find())) {
                notices.add("The reports of " + test + " do not name the methods of its parameterized tests, and its "
                        + "source changed: an invocation of a new method could stand in for a missing one of an old "
                        + "method.");
            }
        });
    }

    /**
     * A class that is no test class any more, while test classes inherit from it. They ran its tests in the baseline
     * too, or do so for the first time, and one of them is enough: a test that two classes ran is still there if one
     * of them runs it. A class of them that is disabled, or that leaves the test out, runs nothing.
     */
    private void compareHandedDown(String test) {
        if (!handedDown(test) || selection.decision() != Decision.FULL && !edited(test)) {
            return;
        }
        List<TestCounts> before = recorded(test);
        for (Unit unit : executedUnits(before)) {
            int then = sum(before, unit::executed);
            int now = ranByHeirs(test, unit);
            if (now < then && fate(test, unit) != HeadTests.Fate.GONE) {
                String tasks = inventory.entrySet().stream()
                        .filter(task -> unit.executed(task.getValue().get(test)) > 0).map(Map.Entry::getKey)
                        .collect(Collectors.joining(" and "));
                problem("TEST_NOT_EXECUTED", test, named(test, unit) + " ran '" + unit.name() + "' " + then
                        + " times in " + tasks + " in the baseline. " + test + " does not run on its own any more, and "
                        + "the classes that inherit its tests ran this one " + now + " times: "
                        + String.join(", ", head.heirs(test)) + ".");
                return;
            }
        }
    }

    /** No test class any more, but one that test classes of this run inherit from. */
    private boolean handedDown(String test) {
        return selection.baseCommit() != null && !head.isTest(test) && head.hasClass(test) && current(test).isEmpty()
                && !expectedAnywhere(test) && !head.heirs(test).isEmpty();
    }

    /**
     * How often other classes executed a test that they inherit from the class. A report names a test of the class
     * itself by the class that inherits it, and one of a nested class by the nested class.
     */
    private int ranByHeirs(String test, Unit unit) {
        List<String> heirs = head.isTest(test) ? List.of() : head.heirs(test);
        String reported = unit.reportedClass();
        boolean own = reported.equals(test) || reported.startsWith(test + "$");
        int ran = 0;
        for (var inTask : reports.entrySet()) {
            for (var other : inTask.getValue().entrySet()) {
                if (!isCurrent(inTask.getKey())) {
                    continue;
                }
                for (var ofClass : other.getValue().methods().entrySet()) {
                    boolean heir = heirs.contains(other.getKey());
                    if (heir && ofClass.getKey().equals(reported)
                            || (heir || own) && head.inherits(ofClass.getKey(), reported)) {
                        ran += ofClass.getValue().getOrDefault(unit.name(), 0);
                    }
                }
            }
        }
        return ran;
    }

    /** Whether the class inherited the skipped test from a former test class, which skipped it too and never ran it. */
    private boolean wasHandedDownDisabled(String test, Unit unit) {
        for (SortedMap<String, TestCounts> tests : inventory.values()) {
            for (String former : tests.keySet()) {
                if (!handedDown(former) || !head.heirs(former).contains(test)) {
                    continue;
                }
                List<TestCounts> before = recorded(former);
                for (Unit old : units(before, TestCounts::skippedMethods)) {
                    if (old.name().equals(unit.name()) && sum(before, old::executed) == 0
                            && (old.reportedClass().equals(unit.reportedClass())
                                    || head.inherits(unit.reportedClass(), old.reportedClass()))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Whether an edit that the plan names explains a missing execution. It does not explain one of a test that the
     * sources still have: then a tag, a condition, or a filter keeps it from running. If the reports do not say which
     * method the test was, the edit explains it for a class that did what it had to do apart from that.
     *
     * @param unknown whether it explains a missing execution of a test that the name in the reports does not identify
     */
    private boolean excused(String test, Unit unit, boolean unknown) {
        if (!edited(test)) {
            return false;
        }
        return switch (fate(test, unit)) {
            case GONE -> true;
            case PRESENT -> handedToNested(test, unit) || hasNewInvocations(test, unit.reportedClass());
            case UNKNOWN -> unknown;
        };
    }

    /**
     * An abstract class with a static nested subclass is still a test class. Nothing that the reports name after the
     * abstract class itself ran then, and the subclass executed its test.
     */
    private boolean handedToNested(String test, Unit unit) {
        return current(test).stream().noneMatch(counts -> counts.methods().containsKey(unit.reportedClass())
                        || counts.skippedMethods().containsKey(unit.reportedClass()))
                && ranByHeirs(test, unit) >= sum(sides(test).owed().values(), unit::executed);
    }

    /** A test that became a repeated or parameterized one has invocations with names that are no methods. */
    private boolean hasNewInvocations(String test, String reportedClass) {
        List<TestCounts> before = recorded(test);
        return executedUnits(current(test)).stream().anyMatch(unit -> unit.reportedClass().equals(reportedClass)
                && sum(before, unit::executed) == 0 && !unit.name().endsWith("()")
                && !head.declares(reportedClass, unit.name()));
    }

    private HeadTests.Fate fate(String test, Unit unit) {
        return head.fate(test, unit.reportedClass(), unit.name());
    }

    private String stillThere(String test, Unit unit) {
        return edited(test) && fate(test, unit) == HeadTests.Fate.PRESENT ? " The method is still there, so the edit "
                + "did not remove the test: a tag, a condition, or a filter keeps it from running." : "";
    }

    /**
     * A test of the baseline that this run should show and does not. This does not depend on whether an edit explains
     * it, unlike {@code FEWER_TESTS}: a skipped test that the baseline does not know can be the same one with another
     * name.
     *
     * @return a clause for a message, or empty
     */
    private Optional<String> lostTest() {
        if (lostTest == null) {
            SortedSet<String> tests = new TreeSet<>();
            inventory.values().forEach(ofTask -> tests.addAll(ofTask.keySet()));
            lostTest = tests.stream().map(this::lostTestOf).filter(Objects::nonNull).findFirst();
        }
        return lostTest;
    }

    private String lostTestOf(String test) {
        List<TestCounts> before = recorded(test);
        SortedSet<Unit> units = executedUnits(before);
        if (units.isEmpty()) {
            return null;
        }
        if (!head.isTest(test) && current(test).isEmpty()) {
            boolean stillRun = handedDown(test) && units.stream()
                    .allMatch(unit -> ranByHeirs(test, unit) >= sum(before, unit::executed));
            return stillRun ? null : test + " of the baseline is not a test class any more";
        }
        Sides of = sides(test);
        for (var place : of.owed().entrySet()) {
            TestCounts now = of.now().get(place.getKey());
            for (Unit unit : executedUnits(List.of(place.getValue()))) {
                if (unit.executed(now) < unit.executed(place.getValue()) && missing(of, unit::executed) > 0) {
                    return now == null ? test + " of the baseline did not run in " + place.getKey()
                            : named(test, unit) + " ran '" + unit.name() + "' " + unit.executed(now) + " times in "
                                    + place.getKey() + " and " + unit.executed(place.getValue())
                                    + " times in the baseline";
                }
            }
        }
        return null;
    }

    private Sides sides(String test) {
        return sides.computeIfAbsent(test, name -> {
            SortedMap<String, TestCounts> now = new TreeMap<>();
            reports.forEach((task, tests) -> {
                if (tests.containsKey(name) && tests.get(name).tests() > 0) {
                    now.put(task, tests.get(name));
                }
            });
            SortedMap<String, TestCounts> owed = new TreeMap<>();
            inventory.forEach((task, tests) -> {
                if (tests.containsKey(name) && (now.containsKey(task) || owes(task, name))) {
                    owed.put(task, tests.get(name));
                }
            });
            return new Sides(owed, now);
        });
    }

    /**
     * Whether a class without a result in a task still owes what the task ran of it. A scoped plan can leave it out,
     * and a deleted class owes nothing. If the task does not have the class any more, but others do, it moved, or the
     * task was renamed. Without a commit to compare with, nothing explains a missing result.
     */
    private boolean owes(String task, String test) {
        if (selection.expects(task, test) || selection.baseCommit() == null) {
            return true;
        }
        boolean left = !head.isTest(task, test) || !selection.selectedTests().containsKey(task);
        return head.isTest(test) && left && (selection.decision() == Decision.FULL
                || expectedAnywhere(test) || !current(test).isEmpty());
    }

    /**
     * What is missing after every execution elsewhere was counted once. Results of another plan count only in their own
     * task, where they are a problem already.
     */
    private int missing(Sides of, Count count) {
        int missing = 0;
        for (var place : of.owed().entrySet()) {
            TestCounts now = of.now().get(place.getKey());
            missing += Math.max(0, count.of(place.getValue()) - (now == null ? 0 : count.of(now)));
        }
        for (var place : of.now().entrySet()) {
            TestCounts before = of.owed().get(place.getKey());
            if (isCurrent(place.getKey())) {
                missing -= Math.max(0, count.of(place.getValue()) - (before == null ? 0 : count.of(before)));
            }
        }
        return Math.max(0, missing);
    }

    private static int sum(Collection<TestCounts> counts, Count count) {
        return counts.stream().mapToInt(count::of).sum();
    }

    private interface Methods {
        SortedMap<String, SortedMap<String, Integer>> of(TestCounts counts);
    }

    private static SortedSet<Unit> executedUnits(Collection<TestCounts> counts) {
        return units(counts, TestCounts::methods);
    }

    private static SortedSet<Unit> units(Collection<TestCounts> counts, Methods methods) {
        SortedSet<Unit> units = new TreeSet<>();
        counts.forEach(one -> methods.of(one).forEach((reported, names) -> names.keySet()
                .forEach(name -> units.add(new Unit(reported, name)))));
        return units;
    }

    /** What the baseline has of a class in each task. */
    private List<TestCounts> recorded(String test) {
        return inventory.values().stream().map(tests -> tests.get(test)).filter(Objects::nonNull).toList();
    }

    private TestCounts recorded(String task, String test) {
        return inventory.getOrDefault(task, new TreeMap<>()).get(test);
    }

    /** The results of a class that belong to this plan. */
    private List<TestCounts> current(String test) {
        return reports.entrySet().stream().filter(task -> isCurrent(task.getKey()))
                .map(task -> task.getValue().get(test)).filter(counts -> counts != null && counts.tests() > 0).toList();
    }

    private boolean isCurrent(String task) {
        return input.plan().planId().equals(input.executions().get(task));
    }

    private boolean expectedAnywhere(String test) {
        return selection.selectedTests().keySet().stream().anyMatch(task -> selection.expects(task, test));
    }

    /** A reported class for a message, with the test class that ran it if its name does not say that. */
    private static String named(String test, Unit unit) {
        String reported = unit.reportedClass();
        return reported.equals(test) || reported.startsWith(test + "$") ? reported
                : reported + " (run by " + test + ")";
    }

    private boolean sourceChanged(String test) {
        // An unknown source may have changed.
        return head.family(test).values().stream().map(ClassInfo::sourceFile)
                .anyMatch(source -> source == null || selection.changedFiles().contains(source));
    }

    /**
     * True if the source of the test, of a nested class, or of a base class changed in a way that can remove tests.
     * Those edits are known by path; an append-only edit cannot explain a missing test. Neither can a class whose
     * source is unknown. The plan names the deletion of a class that was renamed.
     */
    private boolean edited(String test) {
        if (selection.baseCommit() == null) {
            // The plan could not compare the sources with those of the baseline, so no edit is known.
            return false;
        }
        Set<String> sources = input.plan().appendOnlyEnforced()
                ? selection.escalations().stream().filter(reason -> reason.code().equals("TEST_WEAKENED"))
                        .map(Reason::subject).collect(Collectors.toSet())
                : selection.changedFiles().stream().map(NodeIds::fileNode).collect(Collectors.toSet());
        return renamed.containsValue(test) || head.family(test).values().stream().map(ClassInfo::sourceFile)
                .filter(Objects::nonNull).map(NodeIds::fileNode).anyMatch(sources::contains);
    }

    /**
     * Why an edit of the test does not excuse a missing test, as the end of a message: the reason for which the plan
     * had no commit to compare with, and what to do about it.
     */
    private String withoutComparison() {
        if (selection.baseCommit() != null) {
            return "";
        }
        String cause = selection.escalations().stream().filter(reason -> reason.code().startsWith("BASELINE_"))
                .findFirst().map(reason -> reason.message() + (reason.code().equals("BASELINE_UNSEALED")
                        ? " A run that can check the seal of the baseline decides, normally that of CI with the seal key."
                        : "")).orElse("See the reasons for the complete run.");
        return " The plan could not compare the sources with the commit of the baseline, so an edit of the test "
                + "cannot explain it: " + cause;
    }

    private void problem(String code, String subject, String message) {
        problems.add(new Reason(code, subject, message, List.of()));
    }
}
