package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The results of the nested classes that several test classes run, because they inherit them from a base class.
 *
 * <p>A report names such a class as it is declared, and nothing in it names the test class that ran it. A baseline
 * and the results of a run list the results of the nested class in the entry of every test class that ran in the task
 * ({@link ReportOwners}): the same results each time, not one set for each class. Here they are taken out of the
 * entries again and compared once, as the results of the group of test classes that run the nested class. So a result
 * of the nested class is never evidence for one class of the group. What a class has of its own decides whether it
 * ran and in which task, as for any class, and for a class that has nothing of its own the group decides.
 *
 * <p>In the baseline, each test class that ran the nested class in a task is one run of it. For a checked run, every
 * class of the group that the plan expects owes runs: those of the baseline if nothing that the plan names can have
 * changed where the class runs, else one for each task in which it has results of its own, and at least one.
 *
 * <p>If the classes and their tasks are those of the baseline, each task is compared with itself, name by name. If
 * not, there is one balance for each name over all tasks: a result cannot say for which class it is missing, but the
 * number of them can say that one is missing. The balance takes it that classes which ran a name as often as each
 * other in the baseline, so that the number of its results divides evenly among them, each ran it that often. Then
 * each run that is due owes that number. If they did not run a name equally often (a condition or parameters that
 * depend on the subclass), a class that is gone is taken to have run the name least and to have skipped it most, and
 * a new class to run it and not to skip it: the bounds that can hide no loss. A run that they refuse can still be
 * right, and the message says what to do then.
 */
final class SharedResults {

    /** The name of a test that is a method, as JUnit writes it: one result for each run of its class. */
    private static final Pattern METHOD = Pattern.compile("^[^\\[(]+\\([^()]*\\)$");

    /** What the verifier knows about the plan and the run. */
    interface Plan {

        /** The test tasks of the plan. */
        Collection<String> tasks();

        /** Whether the class has to show a result in the task. */
        boolean expects(String task, String test);

        /**
         * Whether the plan names an edit that can take tests away from the class: an edit of its source or of a
         * source that decides which tests it has.
         */
        boolean mayLoseTests(String className);

        /** Whether the plan compared the sources with those of the baseline, so that it can name an edit at all. */
        boolean compared();
    }

    /**
     * @param code    {@code FEWER_TESTS} or {@code TEST_NOT_EXECUTED}
     * @param subject the nested class, or the test class that did not run
     */
    record Problem(String code, String subject, String message) {
    }

    /**
     * A name that was skipped more often than the baseline explains.
     *
     * @param skip      what was skipped, as the beginning of a sentence
     * @param explained what the baseline has, as the end of that sentence and what follows it
     */
    record Skip(String nestedClass, String name, String skip, String explained) {
    }

    /** The results of a nested class in one task, and the test classes whose entries list them. */
    private record Unit(SortedSet<String> tests, SortedMap<String, Integer> executed,
            SortedMap<String, Integer> skipped) {
    }

    private final Plan plan;
    private final ReportOwners owners;
    /** Nested class to task to its results. */
    private final SortedMap<String, SortedMap<String, Unit>> recorded = new TreeMap<>();
    private final SortedMap<String, SortedMap<String, Unit>> ran = new TreeMap<>();
    private final SortedSet<String> shared = new TreeSet<>();
    private final Set<String> members = new HashSet<>();
    /** Test class to the number of tasks of this run in which it has results of its own. */
    private final Map<String, Integer> ownTasks = new TreeMap<>();
    private final SortedSet<String> current;
    private final List<Problem> problems = new ArrayList<>();
    private final List<Skip> skips = new ArrayList<>();
    private final List<String> notices = new ArrayList<>();
    private String lost;

    /**
     * @param inventory the entries of the baseline by task, empty without a baseline
     * @param reports   the entries of the run by task
     * @param current   the tasks whose results belong to this run
     */
    SharedResults(SortedMap<String, SortedMap<String, TestCounts>> inventory,
            SortedMap<String, SortedMap<String, TestCounts>> reports, Collection<String> current, ReportOwners owners,
            Plan plan) {
        this.plan = plan;
        this.owners = owners;
        this.current = new TreeSet<>(current);
        collect(inventory, recorded);
        SortedMap<String, SortedMap<String, TestCounts>> ofThisRun = new TreeMap<>(reports);
        ofThisRun.keySet().retainAll(this.current);
        collect(ofThisRun, ran);
        SortedSet<String> classes = new TreeSet<>(recorded.keySet());
        classes.addAll(ran.keySet());
        for (String nested : classes) {
            Set<String> tests = new HashSet<>(heirs(nested));
            units(recorded, nested).values().forEach(unit -> tests.addAll(unit.tests()));
            units(ran, nested).values().forEach(unit -> tests.addAll(unit.tests()));
            if (tests.size() > 1) {
                shared.add(nested);
                members.addAll(heirs(nested));
            }
        }
        own(ofThisRun).values()
                .forEach(tests -> tests.keySet().forEach(test -> ownTasks.merge(test, 1, Integer::sum)));
        shared.forEach(this::check);
    }

    private static void collect(SortedMap<String, SortedMap<String, TestCounts>> entries,
            SortedMap<String, SortedMap<String, Unit>> units) {
        entries.forEach((task, tests) -> tests.forEach((test, counts) -> {
            SortedSet<String> reported = new TreeSet<>(counts.methods().keySet());
            reported.addAll(counts.skippedMethods().keySet());
            for (String reportedClass : reported) {
                if (!ReportOwners.topLevel(reportedClass).equals(reportedClass)) {
                    // Every entry of the task has the same results of the class.
                    units.computeIfAbsent(reportedClass, key -> new TreeMap<>()).computeIfAbsent(task,
                            key -> new Unit(new TreeSet<>(), part(counts.methods(), reportedClass),
                                    part(counts.skippedMethods(), reportedClass))).tests().add(test);
                }
            }
        }));
    }

    private static SortedMap<String, Integer> part(SortedMap<String, SortedMap<String, Integer>> methods,
            String reportedClass) {
        return methods.getOrDefault(reportedClass, new TreeMap<>());
    }

    private static SortedMap<String, Unit> units(SortedMap<String, SortedMap<String, Unit>> all, String nested) {
        return all.getOrDefault(nested, new TreeMap<>());
    }

    /** The test classes that run the nested class and that the plan expects in some task. */
    private SortedSet<String> heirs(String nested) {
        SortedSet<String> heirs = new TreeSet<>(owners.heirs(nested));
        heirs.removeIf(heir -> plan.tasks().stream().noneMatch(task -> plan.expects(task, heir)));
        return heirs;
    }

    /**
     * @return the entries with what each class has of its own: without the results of the nested classes that it
     *         shares, and without a class that has nothing else
     */
    SortedMap<String, SortedMap<String, TestCounts>> own(SortedMap<String, SortedMap<String, TestCounts>> entries) {
        SortedMap<String, SortedMap<String, TestCounts>> result = new TreeMap<>();
        entries.forEach((task, tests) -> {
            SortedMap<String, TestCounts> kept = new TreeMap<>();
            tests.forEach((test, counts) -> {
                TestCounts own = own(counts);
                if (own != null) {
                    kept.put(test, own);
                }
            });
            result.put(task, kept);
        });
        return result;
    }

    private TestCounts own(TestCounts counts) {
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>(counts.methods());
        SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>(counts.skippedMethods());
        int executed = 0;
        int skipped = 0;
        for (String nested : shared) {
            executed += sum(part(methods, nested));
            skipped += sum(part(skippedMethods, nested));
            methods.remove(nested);
            skippedMethods.remove(nested);
        }
        if (executed + skipped == 0) {
            return counts;
        }
        int tests = counts.tests() - executed - skipped;
        return tests == 0 ? null
                : new TestCounts(tests, counts.skipped() - skipped, counts.failed(), methods, skippedMethods);
    }

    private static int sum(SortedMap<String, Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** Whether the class runs a shared nested class, so that the results of that class say whether it ran. */
    boolean decides(String test) {
        return members.contains(test);
    }

    /** What is wrong with the results of the shared nested classes. */
    List<Problem> problems() {
        return problems;
    }

    /** The skips that the baseline does not explain. Whether they are a problem depends on the rest of the run. */
    List<Skip> skips() {
        return skips;
    }

    /** What the results cannot rule out. */
    List<String> notices() {
        return notices;
    }

    /**
     * @return a test of the baseline that this run should show and does not, whether an edit explains that or not, as a
     *         clause for a message; {@code null} if there is none
     */
    String lost() {
        return lost;
    }

    private void check(String nested) {
        SortedMap<String, Unit> before = units(recorded, nested);
        SortedSet<String> heirs = heirs(nested);
        int runs = before.values().stream().mapToInt(unit -> unit.tests().size()).sum();
        int kept = 0;
        int owed = 0;
        boolean settled = true;
        List<String> owing = new ArrayList<>();
        for (String heir : heirs) {
            List<String> tasks = before.entrySet().stream().filter(entry -> entry.getValue().tests().contains(heir))
                    .map(Map.Entry::getKey).toList();
            // Nothing that the plan names can have changed where the class runs.
            boolean stable = !tasks.isEmpty() && !plan.mayLoseTests(heir)
                    && tasks.stream().allMatch(task -> plan.expects(task, heir));
            int owes = stable ? tasks.size() : Math.max(1, ownTasks.getOrDefault(heir, 0));
            settled &= stable;
            kept += Math.min(tasks.size(), owes);
            owed += owes;
            owing.add(heir + (owes == 1 ? "" : " (" + owes + " tasks)"));
        }
        if (!plan.compared() && kept < runs) {
            // No edit is known, so nothing explains a class that is gone: its runs are still due.
            owing.add((runs - kept) + " of classes that do not run it any more");
            owed += runs - kept;
            kept = runs;
        }
        if (owed == 0) {
            return;
        }
        Group group = new Group(nested, before, units(ran, nested), String.join(", ", owing));
        if (settled && kept == runs && owed == runs) {
            SortedSet<String> tasks = new TreeSet<>(before.keySet());
            tasks.addAll(group.now().keySet());
            for (String task : tasks) {
                int inTask = before.containsKey(task) ? before.get(task).tests().size() : 0;
                balance(group, List.of(task), inTask, inTask, inTask);
            }
        } else {
            SortedSet<String> tasks = new TreeSet<>(before.keySet());
            tasks.addAll(current);
            balance(group, tasks, runs, owed, kept);
            checkRuns(group, heirs, runs, owed);
        }
    }

    /**
     * @param before what the baseline has of the nested class, by task
     * @param now    what this run has of it, by task
     * @param owing  the classes that owe a run, for a message
     */
    private record Group(String nested, SortedMap<String, Unit> before, SortedMap<String, Unit> now, String owing) {

        int count(SortedMap<String, Unit> units, Collection<String> tasks, boolean skipped, String name) {
            int count = 0;
            for (String task : tasks) {
                Unit unit = units.get(task);
                if (unit != null) {
                    count += (skipped ? unit.skipped() : unit.executed()).getOrDefault(name, 0);
                }
            }
            return count;
        }

        SortedSet<String> names(Collection<String> tasks) {
            SortedSet<String> names = new TreeSet<>();
            for (SortedMap<String, Unit> units : List.of(before, now)) {
                for (String task : tasks) {
                    Unit unit = units.get(task);
                    if (unit != null) {
                        names.addAll(unit.executed().keySet());
                        names.addAll(unit.skipped().keySet());
                    }
                }
            }
            return names;
        }
    }

    /**
     * Compares the results of a nested class in some tasks with those of the baseline in the same tasks.
     *
     * @param runs the runs of the nested class in the baseline: one for each test class in each task
     * @param owed the runs that are due now
     * @param kept the runs of the baseline that are among them: those of a class that is still there
     */
    private void balance(Group group, Collection<String> tasks, int runs, int owed, int kept) {
        String nested = group.nested();
        String where = where(tasks);
        boolean excused = plan.mayLoseTests(ReportOwners.topLevel(nested));
        for (String name : group.names(tasks)) {
            int ranBefore = group.count(group.before(), tasks, false, name);
            int skippedBefore = group.count(group.before(), tasks, true, name);
            int ranNow = group.count(group.now(), tasks, false, name);
            int skippedNow = group.count(group.now(), tasks, true, name);
            String skip = nested + " skipped '" + name + "' " + skippedNow + " times " + where;
            int results = ranBefore + skippedBefore;
            if (results == 0) {
                if (skippedNow > 0) {
                    skips.add(new Skip(nested, name, skip, "and 0 times in the baseline."));
                }
                continue;
            }
            boolean same = owed == runs && kept == runs;
            // Divisible by the runs: each run had as many. Else one run can have had them all.
            boolean equalResults = results % runs == 0;
            boolean equalRuns = ranBefore % runs == 0 && skippedBefore % runs == 0;
            int ofOneRun = equalResults ? results / runs : results;
            int maxSkips = equalRuns ? skippedBefore / runs * owed
                    : Math.max(0, skippedBefore - ofOneRun * (runs - kept));
            int need = equalResults ? ofOneRun * owed : kept > 0 ? ranBefore + maxSkips : 0;
            String unequal = same || equalRuns ? "" : " In the baseline, " + runs + " test classes together ran it "
                    + ranBefore + " times and skipped it " + skippedBefore + " times, so not all of them equally "
                    + "often, and the classes are not the same now. A report names the nested class and not the test "
                    + "class that ran a test, so the check takes it that a class which is gone ran the test least and "
                    + "skipped it most, and that a new class runs it. If that is not so, nothing is missing, and the "
                    + "reports cannot show it. Declare '" + name + "' in the test classes that run it instead of in "
                    + nested + ": a report names them.";
            if (skippedNow > maxSkips) {
                skips.add(new Skip(nested, name, skip, same ? "and " + skippedBefore + " times in the baseline."
                        : equalRuns ? "and " + skippedBefore / runs + " times for each test class that ran it in the "
                                + "baseline. Due now: " + group.owing() + "."
                                : "and the baseline explains " + maxSkips + " of them." + unequal));
            }
            String missing = null;
            if (ranNow < need - maxSkips) {
                missing = nested + " ran '" + name + "' " + ranNow + " times " + where + (same
                        ? ", and " + ranBefore + " times in the baseline"
                        : equalRuns ? ", and " + ranBefore / runs + " times for each test class that ran it in the "
                                + "baseline. Due now: " + group.owing()
                                : ", and has to run " + (need - maxSkips) + " times");
            } else if (ranNow + Math.min(skippedNow, maxSkips) < need) {
                missing = nested + " has " + (ranNow + skippedNow) + " results of '" + name + "' " + where + (same
                        ? ", and " + results + " in the baseline"
                        : equalResults ? ", and " + ofOneRun + " for each test class that ran it in the baseline. Due "
                                + "now: " + group.owing() : ", and needs " + need);
            }
            if (missing != null) {
                if (lost == null) {
                    lost = missing;
                }
                if (!excused) {
                    problems.add(new Problem("FEWER_TESTS", nested, missing + "." + unequal));
                }
            }
        }
    }

    /**
     * A class without a result of its own has run only if the nested class has the results of as many runs as are
     * due. The balance says so for every name of the baseline, unless an edit of the nested class excuses a name, or
     * the baseline does not have the nested class.
     *
     * <p>The names that every class ran equally often in the baseline say how many runs there were: each run has as
     * many results of such a name as then. A name with fewer runs than another one decides, and a name without a
     * result does not count, because an edit can have removed its test. Without such a name, the names that the
     * baseline does not know say it. A method has one result for each run. Other new names, such as the invocations
     * of a parameterized test, can depend on the test class or come up for two methods, so they count only if there
     * is no method: then the most frequent one counts as one result for each run, with a notice. Names that the
     * classes of the baseline did not run equally often say nothing, and with them alone no run is shown.
     */
    private void checkRuns(Group group, SortedSet<String> heirs, int runs, int owed) {
        List<String> silent = heirs.stream().filter(heir -> !ownTasks.containsKey(heir)).toList();
        if (silent.isEmpty()) {
            return;
        }
        Collection<String> before = group.before().keySet();
        int ofKnownNames = Integer.MAX_VALUE;
        int ofMethods = Integer.MAX_VALUE;
        int ofOtherNames = 0;
        boolean unequal = false;
        for (String name : group.names(current)) {
            int results = group.count(group.now(), current, false, name)
                    + group.count(group.now(), current, true, name);
            int known = group.count(group.before(), before, false, name)
                    + group.count(group.before(), before, true, name);
            if (results == 0) {
                continue;
            }
            if (known == 0 && METHOD.matcher(name).matches()) {
                ofMethods = Math.min(ofMethods, results);
            } else if (known == 0) {
                ofOtherNames = Math.max(ofOtherNames, results);
            } else if (known % runs == 0) {
                ofKnownNames = Math.min(ofKnownNames, results / (known / runs));
            } else {
                unequal = true;
            }
        }
        boolean named = ofKnownNames != Integer.MAX_VALUE || ofMethods != Integer.MAX_VALUE;
        int shown = ofKnownNames != Integer.MAX_VALUE ? ofKnownNames : named ? ofMethods : ofOtherNames;
        String results = group.nested() + ", whose results " + where(current);
        if (shown < owed) {
            // Results of names that say nothing are not the results of no run.
            String evidence = !named && ofOtherNames == 0 && unequal ? " do not show how many runs they are of, "
                    + "because the test classes of the baseline did not run its tests equally often"
                    : " are those of " + shown + " runs";
            for (String heir : silent) {
                problems.add(new Problem("TEST_NOT_EXECUTED", heir, heir + " was selected and has no result of its "
                        + "own. It inherits " + results + evidence + ". Due now: " + group.owing() + ". If it did "
                        + "run, the reports cannot show it: a test that is declared in " + heir + " itself would."));
            }
        } else if (!named) {
            notices.add(String.join(", ", silent) + (silent.size() == 1 ? " has no result of its own. It inherits "
                    : " have no result of their own. They inherit ") + results + " are those of " + shown
                    + " runs if the most frequent name has one result for each run. The reports do not name the "
                    + "methods of these tests, so a name that comes up several times in a run could stand in for a "
                    + "run that is missing.");
        }
    }

    private static String where(Collection<String> tasks) {
        return tasks.isEmpty() ? "in this run" : tasks.size() == 1 ? "in " + tasks.iterator().next()
                : "in " + String.join(" and ", tasks) + " together";
    }
}
