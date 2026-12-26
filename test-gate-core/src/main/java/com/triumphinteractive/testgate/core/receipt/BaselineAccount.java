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
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * What the tests of the baseline still owe to this run, over all test tasks.
 *
 * <p>The unit is one test of one test class: the class that ran it, the class that the report names, and the method. For
 * each unit the baseline says how often each task executed it. An execution that is missing in its task has to be found
 * in the results of the same class in some task, a new one too, and each execution counts once. A class that hands its
 * tests down, because it became abstract, owes them until the classes that inherit them execute them. A renamed class
 * starts without history.
 *
 * <p>Only an edit that the plan names excuses a missing execution, and only if it can have removed that test: a test
 * that the sources still have was not removed. No edit excuses a skip in the place of an execution.
 */
final class BaselineAccount {

    /** A method or feature of the class that the report names. */
    private record Unit(String reportedClass, String name) implements Comparable<Unit> {

        int executed(TestCounts counts) {
            return counts == null ? 0 : count(counts.methods());
        }

        int skipped(TestCounts counts) {
            return counts == null ? 0 : count(counts.skippedMethods());
        }

        int results(TestCounts counts) {
            return executed(counts) + skipped(counts);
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
    private final TestDeclarations head;
    private final TestDeclarations base;
    private final Set<String> edits;
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory;
    private final SortedMap<String, SortedMap<String, TestCounts>> reports;
    private final Map<String, Sides> sides = new HashMap<>();
    private final List<Reason> problems = new ArrayList<>();
    private final SortedSet<String> notices = new TreeSet<>();

    BaselineAccount(RunInput input) {
        this.input = input;
        this.selection = input.plan().selection();
        this.head = new TestDeclarations(input.head());
        this.base = new TestDeclarations(input.base() == null ? input.head() : input.base());
        this.reports = head.resolve(input.reports(), base);
        this.edits = selection.baseCommit() == null ? Set.of() : input.plan().appendOnlyEnforced()
                ? selection.escalations().stream().filter(reason -> reason.code().equals("TEST_WEAKENED"))
                        .map(Reason::subject).collect(Collectors.toSet())
                : selection.changedFiles().stream().map(NodeIds::fileNode).collect(Collectors.toSet());
        if (!edits.isEmpty()) {
            // Without any compiled class from that file the plan cannot confirm what the edit removed.
            selection.escalations().stream().filter(reason -> reason.code().equals("TEST_DISCOVERY_CHANGED"))
                    .map(Reason::subject).forEach(edits::remove);
        }
        this.inventory = input.baseline() == null ? new TreeMap<>() : base.resolve(input.baseline().inventory(), head);
    }

    List<Reason> problems() {
        return problems;
    }

    SortedSet<String> notices() {
        return notices;
    }

    /** Whether the baseline has results of the class in some task. */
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
                if (!excused(test, unit)) {
                    return start + named(test, unit) + " ran '" + unit.name() + "' " + sum(current(test), unit::executed)
                            + " times in the other tasks, and " + sum(of.owed().values(), unit::executed)
                            + " times in the baseline." + stillThere(test, unit) + withoutComparison();
                }
                excused = true;
            }
        }
        if (!excused && !edited(test) && missing(of, TestCounts::tests) > 0) {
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
        if (!head.hasClass(test)) {
            return " Its compiled class is missing. Check the test source sets, compilation and exclusions.";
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
            if (handedDown(test) && current(test).isEmpty() && !expectedAnywhere(test)) {
                compareHandedDown(test);
            } else {
                compareExecutions(test, of, newSkips);
            }
            if (of.owed().isEmpty() && !head.hasClass(test) && editedClass(test)) {
                for (Unit unit : executedUnits(recorded(test))) {
                    lostRunner(test, unit);
                    noticeRemoval(test, unit);
                }
            }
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
            for (String task : more.keySet()) {
                String skip = named(test, unit) + " skipped '" + unit.name() + "' " + unit.skipped(of.now().get(task))
                        + " times in " + task;
                int then = unit.skipped(recorded(task, test));
                if (known) {
                    problem("NEW_SKIP", test, skip + ", and " + then + " times in the baseline.");
                    newSkips.add(unit);
                } else {
                    notices.add(skip + ". The baseline does not know this test. Check that it is meant to be skipped.");
                }
            }
        }
        // A disabled test can start running. Extra rows of a different method cannot replace it.
        // A short class total is already reported by the execution comparison.
        if (!edited(test) && missing(of, TestCounts::tests) == 0) {
            for (Unit unit : units(of.owed().values(), TestCounts::skippedMethods)) {
                if (missing(of, unit::results) > 0 && missing(of, unit::executed) == 0) {
                    problem("FEWER_TESTS", test, named(test, unit) + " has fewer results of '" + unit.name()
                            + "' than in the baseline, including skips." + withoutComparison());
                }
            }
        }
        return newSkips;
    }

    /** Count the invocations of each method over the tasks that owed it. */
    private void compareExecutions(String test, Sides of, SortedSet<Unit> newSkips) {
        boolean ran = !current(test).isEmpty();
        boolean edited = edited(test);
        of.owed().forEach((task, before) -> {
            TestCounts now = of.now().get(task);
            if (now == null && (selection.expects(task, test) || !ran && expectedAnywhere(test))) {
                return;
            }
            if (now == null && !ran) {
                if (executedUnits(List.of(before)).stream().allMatch(unit -> removed(test, unit))
                        && (before.tests() > before.skipped() || edited)) {
                    return;
                }
                problem("FEWER_TESTS", test, test + " ran " + before.tests() + " tests in " + task
                        + " in the baseline, and this run has no result of it." + withoutComparison());
                return;
            }
            String where = now == null ? "in the other tasks" : "in " + task;
            Collection<TestCounts> prior = now == null ? of.owed().values() : List.of(before);
            String origin = now != null || prior.size() > 1 ? "in the baseline."
                    : "in the baseline of " + task + ", which does not have the class any more.";
            boolean explained = edited;
            for (Unit unit : executedUnits(List.of(before))) {
                if (unit.executed(now) < unit.executed(before) && missing(of, unit::executed) > 0) {
                    if (excused(test, unit) || edited && newSkips.contains(unit)) {
                        explained = true;
                        continue;
                    }
                    problem("FEWER_TESTS", test, named(test, unit) + " ran '" + unit.name() + "' "
                            + (now == null ? sum(current(test), unit::executed) : unit.executed(now)) + " times "
                            + where + ", and " + sum(prior, unit::executed) + " times " + origin + stillThere(test, unit)
                            + withoutComparison());
                }
            }
            if (explained) {
                return;
            }
            int tests = now == null ? sum(current(test), TestCounts::tests) : now.tests();
            if (tests < sum(prior, TestCounts::tests) && missing(of, TestCounts::tests) > 0) {
                problem("FEWER_TESTS", test, test + " ran " + tests + " tests " + where + ", and " + sum(prior, TestCounts::tests)
                        + " " + origin + withoutComparison());
            }
        });
    }

    /** A named change to abstract removes the parent's independent run, never the last run of its tests. */
    private void compareHandedDown(String test) {
        List<TestCounts> before = recorded(test);
        for (Unit unit : executedUnits(before)) {
            int then = sum(before, unit::executed);
            Inherited now = ranByHeirs(test, unit);
            if (!now.enough() && !removed(test, unit)) {
                String tasks = inventory.entrySet().stream()
                        .filter(task -> unit.executed(task.getValue().get(test)) > 0).map(Map.Entry::getKey)
                        .collect(Collectors.joining(" and "));
                problem("TEST_NOT_EXECUTED", test, named(test, unit) + " ran '" + unit.name() + "' " + then
                        + " times in " + tasks + " in the baseline. " + test + " does not run on its own any more, and "
                        + "the classes that inherit its tests ran this one " + now.executions() + " times: "
                        + String.join(", ", head.heirs(test)) + ".");
                return;
            }
        }
    }

    /** Making the parent abstract alone does not shrink a table or a repetition count. */
    private boolean changedBeyondAbstract(String test) {
        String name = test.replace('.', '/');
        ClassInfo before = input.base().classes().get(name);
        ClassInfo now = input.head().classes().get(name);
        return now.concreteShapeDigest() != null && (!before.shapeDigest().equals(now.concreteShapeDigest())
                || !before.methodDigests().equals(now.methodDigests()));
    }

    private boolean handedDown(String test) {
        return head.isAbstract(test) && base.hasClass(test) && !base.isAbstract(test) && editedClass(test);
    }

    private record Inherited(int executions, boolean enough) {
    }

    /** Each subclass must stand on its own, also when an edit reduced the number of rows. */
    private Inherited ranByHeirs(String test, Unit unit) {
        Map<String, Map<String, Integer>> runs = new TreeMap<>();
        for (String owner : head.heirs(test)) {
            sides(owner).now().forEach((task, counts) -> {
                if (!isCurrent(task)) {
                    return;
                }
                counts.methods().forEach((reported, methods) -> {
                    boolean same = reported.equals(unit.reportedClass());
                    String heir = same ? head.soleHeir(owner, test) : reported;
                    if (heir != null && !head.isAbstract(heir) && head.inherits(heir, test)
                            && (same || head.inherits(reported, unit.reportedClass())) && methods.containsKey(unit.name())) {
                        runs.computeIfAbsent(heir, key -> new TreeMap<>()).merge(task, methods.get(unit.name()), Integer::sum);
                    }
                });
            });
        }
        List<TestCounts> before = recorded(test);
        int then = sum(before, unit::executed);
        int most = 0;
        for (Map<String, Integer> tasks : runs.values()) {
            int ran = tasks.values().stream().mapToInt(Integer::intValue).sum();
            if (ran >= then || changedBeyondAbstract(test) && fewerRows(test, unit, before, tasks.size())) {
                return new Inherited(ran, true);
            }
            most = Math.max(most, ran);
        }
        return new Inherited(most, false);
    }

    private boolean excused(String test, Unit unit) {
        if (removed(test, unit)) {
            return true;
        }
        if (handedDown(test)) {
            return ranByHeirs(test, unit).enough();
        }
        return fewerRows(test, unit, sides(test).owed().values(), executingTasks(current(test), unit));
    }

    private static long executingTasks(Collection<TestCounts> counts, Unit unit) {
        return counts.stream().filter(result -> unit.executed(result) > 0).count();
    }

    private boolean fewerRows(String test, Unit unit, Collection<TestCounts> before, long tasks) {
        // An inheriting class can supply data to a nested test. A suite merely selecting a member cannot.
        if (tasks > 0 && tasks >= executingTasks(before, unit) && (editedFamily(unit.reportedClass())
                || editedFamily(test) && head.family(test).containsKey(unit.reportedClass().replace('.', '/')))) {
            notices.add(named(test, unit) + " ran '" + unit.name() + "' fewer times after an edit of its sources.");
            return true;
        }
        return false;
    }

    /** A suite can change what it selects without removing a single method of the member. */
    private boolean removed(String test, Unit unit) {
        String type = unit.reportedClass();
        if (head.hasClass(type) && editedClass(test) && base.selects(test, type) && !head.selects(test, type)) {
            lostRunner(test, unit);
            notices.add("An edit removed " + type + " from the member list of " + test + ".");
            return true;
        }
        String key = type.replace('.', '/');
        if (editedFamily(test) && base.family(test).containsKey(key) && !head.family(test).containsKey(key)
                && head.hasClass(type)) {
            lostRunner(test, unit);
            noticeRemoval(test, unit);
            return true;
        }
        boolean removed = !head.hasClass(type) ? editedClass(type)
                : !head.declares(type, unit.name()) && (base.declaredIn(type, unit.name(), this::changedSource)
                        || editedFamily(type) && (base.declares(type, unit.name())
                        || base.inheritsLibraryTests(type) && !head.inheritsLibraryTests(type)));
        if (removed) {
            noticeRemoval(test, unit);
        }
        return removed;
    }

    /** Removing a suite does not remove a still runnable member's last execution. */
    private void lostRunner(String test, Unit unit) {
        String type = unit.reportedClass();
        if (!head.isTest(type) || head.isAbstract(type) || !head.declares(type, unit.name())) {
            return;
        }
        boolean ran = reports.entrySet().stream().filter(entry -> isCurrent(entry.getKey()))
                .flatMap(entry -> entry.getValue().values().stream()).anyMatch(counts -> unit.executed(counts) > 0);
        if (!ran) {
            problem("FEWER_TESTS", test, named(test, unit) + " lost its runner, but '" + unit.name()
                    + "' still exists and no task ran it. Check the suite membership and test filters.");
        }
    }

    private boolean changedSource(String path) {
        return selection.baseCommit() != null && path != null && selection.changedFiles().contains(path)
                && selection.escalations().stream().noneMatch(reason -> reason.code().equals("TEST_DISCOVERY_CHANGED")
                        && NodeIds.fileNode(path).equals(reason.subject()));
    }

    private void noticeRemoval(String test, Unit unit) {
        notices.add("An edit removed '" + unit.name() + "' of " + named(test, unit) + ".");
    }

    private String stillThere(String test, Unit unit) {
        if (!edited(test) && (sum(current(test), unit::executed) > 0 || !base.hasClass(unit.reportedClass()))) {
            return " No test source edit explains the drop. Check the input data and filters. If you deliberately "
                    + "removed cases, review the change and record a new baseline.";
        }
        return edited(test) && head.declares(unit.reportedClass(), unit.name()) ? " The method is still there, so the edit "
                + "did not remove the test: a tag, a condition, or a filter keeps it from running." : "";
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
        if (!head.hasClass(test)) {
            return !editedClass(test);
        }
        // Losing the last test annotation is not evidence that the method disappeared.
        if (!head.isTest(test) && base.isTest(task, test) && editedFamily(test)) {
            return true;
        }
        boolean left = !head.isTest(task, test) || !selection.selectedTests().containsKey(task);
        return left && (selection.decision() == Decision.FULL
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

    private boolean editedClass(String type) {
        ClassInfo before = base.family(type).get(type.replace('.', '/'));
        return before != null && changed(before.sourceFile());
    }

    private boolean changed(String source) {
        return source != null && edits.contains(NodeIds.fileNode(source));
    }

    private boolean editedFamily(String type) {
        return !edits.isEmpty() && (base.family(type).values().stream().anyMatch(info -> changed(info.sourceFile()))
                || head.family(type).values().stream().anyMatch(info -> changed(info.sourceFile())));
    }

    private boolean edited(String test) {
        return editedFamily(test) || recorded(test).stream()
                .anyMatch(counts -> counts.methods().keySet().stream().anyMatch(this::editedFamily)
                        || counts.skippedMethods().keySet().stream().anyMatch(this::editedFamily));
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
