package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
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

/** Compares what ran with what was planned. A pure function: it reads no files. */
public final class RunVerifier {

    /** Gradle reports an invocation of a parameterized test without its method. */
    private static final Pattern UNNAMED = Pattern.compile("^\\[[0-9]+\\]");

    /**
     * @param problems       why the run does not pass; empty if it passes
     * @param missedFailures test task to failed classes that the selector would not have chosen
     * @param notices        what the check cannot rule out; for humans
     */
    public record Result(List<Reason> problems, SortedMap<String, SortedSet<String>> missedFailures,
            List<String> notices) {

        public boolean passed() {
            return problems.isEmpty();
        }
    }

    private final RunInput input;
    private final Selection selection;
    /** The results of nested classes that several test classes run. They are in no other check. */
    private final SharedResults shared;
    /** Test task to what each class has of its own in this run, which is all it has unless it shares a nested class. */
    private final SortedMap<String, SortedMap<String, TestCounts>> reports;
    /** The same for the baseline; empty without one. */
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory;
    private final List<Reason> problems = new ArrayList<>();
    private final SortedSet<String> notices = new TreeSet<>();
    /** Empty if no test of the baseline is missing; {@code null} until it is needed. */
    private Optional<String> lostTest;

    private RunVerifier(RunInput input, ReportOwners owners) {
        this.input = input;
        this.selection = input.plan().selection();
        SortedMap<String, SortedMap<String, TestCounts>> recorded = input.baseline() == null ? new TreeMap<>()
                : input.baseline().inventory();
        List<String> current = input.executions().entrySet().stream()
                .filter(marker -> marker.getValue().equals(input.plan().planId())).map(Map.Entry::getKey).toList();
        this.shared = new SharedResults(recorded, input.reports(), current, owners, new SharedResults.Plan() {
                    @Override
                    public Collection<String> tasks() {
                        return selection.selectedTests().keySet();
                    }

                    @Override
                    public boolean expects(String task, String test) {
                        return expectedIn(task, test);
                    }

                    @Override
                    public boolean mayLoseTests(String className) {
                        return RunVerifier.this.mayLoseTests(className);
                    }

                    @Override
                    public boolean compared() {
                        return selection.baseCommit() != null;
                    }
                });
        this.reports = shared.own(input.reports());
        this.inventory = shared.own(recorded);
    }

    public static Result verify(RunInput input) {
        return verify(input, owners(input.head(), input.plan().selection()));
    }

    /** @param owners as {@link #owners} makes them: the ones that the reports were read with */
    public static Result verify(RunInput input, ReportOwners owners) {
        return new RunVerifier(input, owners).verify();
    }

    /** Who ran a reported class in a checked run: the selected classes are the ones that can have run. */
    public static ReportOwners owners(DependencyGraph head, Selection selection) {
        return new ReportOwners(head, selection.selectedTests());
    }

    private Result verify() {
        boolean sameSources = checkInputs();
        checkMarkers();
        checkExecution();
        input.reports().forEach((task, tests) -> tests.forEach((test, counts) -> {
            if (counts.failed() > 0) {
                problem("TEST_FAILED", test, test + " failed in " + task + ".");
            }
        }));
        reports.forEach((task, tests) -> tests.forEach((test, counts) -> checkResult(task, test, counts)));
        checkMovedSkips();
        checkTestsWithoutResult();
        shared.problems().forEach(found -> problem(found.code(), found.subject(), found.message()
                + (found.code().equals("FEWER_TESTS") ? withoutComparison() : "")));
        if (input.baseline() != null) {
            shared.skips().forEach(skip -> checkNewSkip(skip.nestedClass(), skip.skip(), skip.explained(),
                    knownToBaseline(skip.nestedClass(), skip.name())));
        }
        notices.addAll(shared.notices());
        SortedMap<String, SortedSet<String>> missed = sameSources ? missedFailures() : new TreeMap<>();
        missed.forEach((task, tests) -> tests.forEach(test -> problem("MISSED_FAILURE", test, test + " failed in "
                + task + ", but the selector would not have chosen it.")));
        return new Result(List.copyOf(problems), missed, List.copyOf(notices));
    }

    private boolean checkInputs() {
        if (!input.project().equals(input.plan().project())) {
            problem("WRONG_PROJECT", "", "The tests were selected for "
                    + SelectionDocument.describeProject(input.plan().project()) + ", and this run is for "
                    + SelectionDocument.describeProject(input.project()) + ".");
        }
        if (!input.tree().headCommit().equals(selection.headCommit())) {
            problem("HEAD_CHANGED", input.tree().headCommit(), "HEAD was " + selection.headCommit()
                    + " when the tests were selected.");
        }
        // What Git reports covers the whole repository, and the bytes of the source directories cover what Git calls
        // equal or does not look at.
        SortedSet<String> changed = differences(input.plan().fileDigests(), input.tree().digests());
        boolean sameSeal = input.seal().equals(input.plan().seal());
        if (!sameSeal) {
            boolean then = hasKey(input.plan().seal());
            problem("SEAL_CHANGED", "", "The tests were selected with " + (then ? "a" : "no") + " seal key, and this "
                    + "run has " + (!hasKey(input.seal()) ? "none" : then ? "another one" : "one")
                    + ". Both need the same value of " + Seal.KEY_VARIABLE + ".");
        } else if (!input.sourceFilesSha256().equals(input.plan().sourceFilesSha256())) {
            // The digests of the files depend on the key, so they are compared only with the same seal.
            SortedSet<String> local = differences(input.plan().localFiles(), input.localFiles());
            changed.addAll(local);
            if (changed.isEmpty()) {
                problem("WORKING_TREE_CHANGED", "", "The files of the source directories are not the ones that the "
                        + "tests were selected with. Git reports no difference, and the commit contains them, so a "
                        + "file changed in a way that Git calls equal, such as its line endings, or the source "
                        + "directories are other ones.");
            }
        }
        changed.forEach(path -> problem("WORKING_TREE_CHANGED", NodeIds.fileNode(path), path
                + " changed after the tests were selected."));
        if (!input.headGraphSha256().equals(input.plan().headGraphSha256())) {
            problem("HEAD_GRAPH_CHANGED", "", "The graph is not the one that the tests were selected with.");
        }
        boolean sameSources = problems.isEmpty();
        if (!Objects.equals(input.baselineSha256(), input.plan().baselineCoverageSha256())) {
            problem("BASELINE_CHANGED", "", "The baseline is not the one that the tests were selected with.");
        }
        if (!input.toolchain().equals(input.plan().toolchain())) {
            problem("TOOLCHAIN_CHANGED", "", "The toolchain is not the one that the tests were selected with.");
        }
        if (input.killSwitchActive() && selection.decision() == Decision.SCOPED) {
            problem("KILLSWITCH_ACTIVE", "", "The kill-switch was tripped after the tests were selected.");
        }
        return sameSources;
    }

    /** @param policy as {@link Seal#policy} names a seal */
    private static boolean hasKey(String policy) {
        return policy.contains(" ");
    }

    /** Paths that one of the maps lacks or has with another digest. A deleted file has the digest {@code null}. */
    private static SortedSet<String> differences(SortedMap<String, String> before, SortedMap<String, String> now) {
        SortedSet<String> paths = new TreeSet<>(before.keySet());
        paths.addAll(now.keySet());
        paths.removeIf(path -> before.containsKey(path) == now.containsKey(path)
                && Objects.equals(before.get(path), now.get(path)));
        return paths;
    }

    private void checkMarkers() {
        selection.selectedTests().forEach((task, tests) -> {
            String planId = input.executions().get(task);
            if (!tests.isEmpty() && planId == null) {
                problem("TASK_NOT_EXECUTED", task, task + " did not run, or did not finish.");
            }
        });
        input.executions().forEach((task, planId) -> {
            if (!planId.equals(input.plan().planId())) {
                problem("STALE_EXECUTION", task, "The results of " + task + " belong to another plan.");
            }
        });
    }

    private void checkExecution() {
        selection.selectedTests().forEach((task, tests) -> {
            for (String test : tests) {
                if (!executed(task, test) && !excludedFrom(task, test) && expectedIn(task, test)) {
                    if (provenEmpty(task, test)) {
                        notices.add(test + " was selected for " + task + ", which found no test in it. The graph cannot "
                                + "tell whether it is a test, because it depends on a library.");
                    } else if (!baselineCounts(task, test).isEmpty() || !shared.decides(test)) {
                        // Else it has nothing of its own, and the results of the nested class that it inherits say
                        // whether it ran.
                        String why = missingResult(task, test);
                        if (why != null) {
                            problem("TEST_NOT_EXECUTED", test, test + " was selected for " + task
                                    + " but did not run." + why);
                        }
                    }
                }
            }
        });
        input.reports().forEach((task, reports) -> {
            SortedSet<String> selected = selection.selectedTests().get(task);
            if (selected == null) {
                problem("UNSELECTED_TEST_EXECUTED", task, "The plan does not know the test task " + task + ".");
            } else if (selection.decision() == Decision.SCOPED) {
                for (String test : reports.keySet()) {
                    if (!selected.contains(test)) {
                        problem("UNSELECTED_TEST_EXECUTED", test, test + " ran in " + task + " but was not selected.");
                    }
                }
            }
        });
    }

    /**
     * Two test tasks can share their classes and split them by tag. A class that this task did not run in the baseline
     * either only has to run in some other task. Only a result of its own says that it did.
     */
    private boolean excludedFrom(String task, String test) {
        return baselineCounts(task, test).isEmpty() && selection.selectedTests().entrySet().stream()
                .anyMatch(other -> !other.getKey().equals(task) && other.getValue().contains(test)
                        && executed(other.getKey(), test));
    }

    /**
     * An undecided class without a report has no test if the task ran it for this plan: the marker says so. That is
     * no explanation for a class that had tests in the baseline.
     */
    private boolean provenEmpty(String task, String test) {
        boolean hadTests = input.baseline() != null
                && input.baseline().inventory().values().stream().anyMatch(tests -> tests.containsKey(test));
        boolean reported = input.reports().getOrDefault(task, new TreeMap<>()).containsKey(test);
        return input.head().undecidedTests().contains(test) && !hadTests && !reported
                && input.plan().planId().equals(input.executions().get(task));
    }

    /**
     * Why a selected class of the baseline without a result in its task is a problem. It is none if an edit that the
     * plan names can have moved its tests to other tasks, for example a tag that this task leaves out, and these
     * tasks ran every test that the baseline has of the class: then a notice says so.
     *
     * @return the end of a message, or {@code null} if the missing result is no problem
     */
    private String missingResult(String task, String test) {
        if (!inBaseline(task, test)) {
            return "";
        }
        if (selection.baseCommit() == null) {
            return withoutComparison();
        }
        if (input.head().tests().values().stream().noneMatch(tests -> tests.contains(test))) {
            return " The baseline has results of it, the graph finds no test in it, and the plan names no edit of "
                    + "its sources that explains a class without tests. If the graph found its tests before, restore "
                    + "them or delete the class; if another test engine runs it, it has to run.";
        }
        if (!mayLoseTests(test)) {
            return "";
        }
        String start = " The plan names an edit of its sources, which explains a class whose tests run in another test "
                + "task now. But ";
        List<String> others = reports.keySet().stream().filter(other -> currentResult(other, test)).toList();
        if (others.isEmpty()) {
            return start + "no other task has a result of it.";
        }
        TestCounts now = TestCounts.sum(others.stream().map(other -> reports.get(other).get(test)).toList());
        TestCounts before = TestCounts.sum(inventory.values().stream().map(tests -> tests.get(test))
                .filter(Objects::nonNull).toList());
        for (var ofClass : before.methods().entrySet()) {
            for (var method : ofClass.getValue().entrySet()) {
                int ran = count(now.methods(), ofClass.getKey(), method.getKey());
                if (ran < method.getValue()) {
                    return start + ofClass.getKey() + " ran '" + method.getKey() + "' " + ran
                            + " times in the other tasks, and " + method.getValue() + " times in the baseline.";
                }
            }
        }
        if (now.tests() < before.tests()) {
            return start + test + " ran " + now.tests() + " tests in the other tasks, and " + before.tests()
                    + " in the baseline.";
        }
        notices.add(test + " did not run in " + task + ", where it ran in the baseline. The plan names an edit of its "
                + "sources, and the other test tasks ran every test that the baseline has of it.");
        return null;
    }

    /** Whether the class has a result of its own in the task. */
    private boolean executed(String task, String test) {
        SortedMap<String, TestCounts> ofTask = reports.get(task);
        return ofTask != null && ofTask.containsKey(test) && ofTask.get(test).tests() > 0;
    }

    private void checkResult(String task, String test, TestCounts counts) {
        baselineCounts(task, test).forEach(before -> {
            checkSkips(task, test, counts, before);
            checkCounts(test, counts, "in " + task, before, "in the baseline");
        });
    }

    /**
     * The skips of a class in the tasks that have no results of it in the baseline. A class that came from other
     * tasks, by its source set or by a tag, brought its skips along: all that it skips where it is new are compared
     * with all that it skipped where it has no result any more. Whether it may be without a result there is another
     * question, which {@link #checkExecution} and {@link #checkTestsWithoutResult} answer.
     */
    private void checkMovedSkips() {
        if (input.baseline() == null) {
            return;
        }
        SortedMap<String, List<String>> arrived = new TreeMap<>();
        reports.forEach((task, tests) -> tests.keySet().forEach(test -> {
            if (baselineCounts(task, test).isEmpty()) {
                arrived.computeIfAbsent(test, key -> new ArrayList<>()).add(task);
            }
        }));
        arrived.forEach((test, tasks) -> {
            List<TestCounts> left = countsOfLostTasks(test);
            // A task that the baseline has nothing to compare with says nothing about a class that was always there.
            List<String> compared = !left.isEmpty() ? tasks
                    : tasks.stream().filter(task -> !baselineTasks(task).isEmpty()).toList();
            if (!compared.isEmpty()) {
                TestCounts now = TestCounts.sum(compared.stream().map(task -> reports.get(task).get(test)).toList());
                checkSkips(String.join(" and ", compared), test, now, left.isEmpty() ? null : TestCounts.sum(left));
            }
        });
    }

    /**
     * The tests of the baseline that no result of their task stands for. {@link #checkResult} compares the results of
     * a task with the baseline of that task, and a selected test without a result is a problem of its own.
     *
     * <p>A task that had a class and does not have it any more, while other tasks do: the class moved, or it was
     * shared and one task lost it. What the task ran of it must have run in the other tasks.
     *
     * <p>Without a commit to compare with, nothing explains a test of the baseline that is not there: the plan saw no
     * edit, so each one has to show a result.
     */
    private void checkTestsWithoutResult() {
        if (input.baseline() == null) {
            return;
        }
        inventory.forEach((task, tests) -> tests.forEach((test, before) -> {
            boolean compared = reports.keySet().stream().anyMatch(other ->
                    currentResult(other, test) && baselineTasks(other).contains(task));
            if (compared || expectedIn(task, test)) {
                return;
            }
            List<String> others = reports.keySet().stream().filter(other -> currentResult(other, test)).toList();
            boolean moved = input.head().movedFrom(task, test);
            if (!others.isEmpty() && moved) {
                TestCounts elsewhere = TestCounts.sum(others.stream().map(other -> reports.get(other).get(test))
                        .toList());
                checkCounts(test, elsewhere, "in the other tasks", before,
                        "in the baseline of " + task + ", which does not have the class any more");
            } else if (selection.baseCommit() == null || (selection.decision() == Decision.FULL && moved
                    && selection.selectedTests().keySet().stream().noneMatch(other -> expectedIn(other, test)))) {
                problem("FEWER_TESTS", test, test + " ran " + before.tests() + " tests in " + task
                        + " in the baseline, and this run has no result of it." + withoutComparison());
            }
        }));
    }

    private boolean currentResult(String task, String test) {
        return executed(task, test) && input.plan().planId().equals(input.executions().get(task));
    }

    /** A missing report for one of these is already a failure in checkExecution. */
    private boolean expectedIn(String task, String test) {
        return selection.selectedTests().getOrDefault(task, new TreeSet<>()).contains(test)
                && !selection.mayNotRun().getOrDefault(task, new TreeSet<>()).contains(test);
    }

    /** What the baseline counted for a class in the tasks that have no result of it in this run. */
    private List<TestCounts> countsOfLostTasks(String test) {
        List<TestCounts> counts = new ArrayList<>();
        inventory.forEach((task, tests) -> {
            if (tests.containsKey(test) && !currentResult(task, test)) {
                counts.add(tests.get(test));
            }
        });
        return counts;
    }

    /**
     * @param tasks  where {@code counts} are from, for a message
     * @param before what the baseline counted for the class, or {@code null}
     */
    private void checkSkips(String tasks, String test, TestCounts counts, TestCounts before) {
        counts.skippedMethods().forEach((reportedClass, methods) -> methods.forEach((method, now) -> {
            int then = before == null ? 0 : count(before.skippedMethods(), reportedClass, method);
            if (now > then) {
                checkNewSkip(test, reportedClass + " skipped '" + method + "' " + now + " times in " + tasks,
                        "and " + then + " times in the baseline.", knownToBaseline(reportedClass, method));
            }
        }));
    }

    /**
     * Counts are compared per reported class and name. Gradle reports an invocation of a parameterized test as
     * {@code [1] value}, without its method, so methods with equal indexes and values share a count. The sum still
     * shows a missing invocation unless a new one with the same value takes its place, which needs an edit of the
     * test; then the result has a notice.
     *
     * @param where  the tasks of {@code counts}, for a message: {@code in :test}
     * @param origin where {@code expected} is from, for a message: {@code in the baseline}
     */
    private void checkCounts(String test, TestCounts counts, String where, TestCounts before, String origin) {
        if (mayLoseTests(test)) {
            return;
        }
        before.methods().forEach((reportedClass, methods) -> methods.forEach((method, then) -> {
            int now = count(counts.methods(), reportedClass, method);
            if (now < then) {
                problem("FEWER_TESTS", test, reportedClass + " ran '" + method + "' " + now + " times " + where
                        + ", and " + then + " times " + origin + "." + withoutComparison());
            }
        }));
        if (counts.tests() < before.tests()) {
            problem("FEWER_TESTS", test, test + " ran " + counts.tests() + " tests " + where + ", and "
                    + before.tests() + " " + origin + "." + withoutComparison());
        }
        if (sourceChanged(test) && before.methods().values().stream().flatMap(methods -> methods.keySet().stream())
                .anyMatch(name -> UNNAMED.matcher(name).find())) {
            notices.add("The reports of " + test + " do not name the methods of its parameterized tests, and its "
                    + "source changed: an invocation of a new method could stand in for a missing one of an old "
                    + "method.");
        }
    }

    /**
     * A skip takes a test away, unless the test never ran before. That is certain only if the baseline does not know the
     * name in any task, and if every test that it does know is still there: else the skipped test may be a renamed,
     * moved, or replaced one.
     *
     * @param skip      what was skipped, as the beginning of a sentence
     * @param explained what the baseline has of it, as the end of that sentence
     */
    private void checkNewSkip(String test, String skip, String explained, boolean known) {
        if (lostTest == null) {
            lostTest = Optional.ofNullable(lostTest());
        }
        if (!known && lostTest.isEmpty()) {
            notices.add(skip + ". The baseline does not know this test, and every test that it knows is still there, "
                    + "so the skip takes nothing away.");
        } else {
            problem("NEW_SKIP", test, skip + ", " + explained + (known ? ""
                    : " The baseline does not know this test, but " + lostTest.get()
                            + ", so the skipped test may stand in for it."));
        }
    }

    private boolean knownToBaseline(String reportedClass, String method) {
        return input.baseline().inventory().values().stream().flatMap(tests -> tests.values().stream())
                .anyMatch(counts -> count(counts.methods(), reportedClass, method) > 0
                        || count(counts.skippedMethods(), reportedClass, method) > 0);
    }

    /**
     * A test of the baseline that this run should show and does not: its class is no test class any more, it did not
     * run in its task although it was selected or ran in another task, or one of its tests ran less often. This does
     * not depend on whether an edit explains it, unlike {@code FEWER_TESTS}.
     *
     * @return a clause for a message, or {@code null}
     */
    private String lostTest() {
        Set<String> headTests = new HashSet<>();
        input.head().tests().values().forEach(headTests::addAll);
        // Also a class that has nothing but the tests of a nested class which it inherits.
        for (SortedMap<String, TestCounts> tests : input.baseline().inventory().values()) {
            for (String test : tests.keySet()) {
                if (!headTests.contains(test)) {
                    return test + " of the baseline is not a test class any more";
                }
            }
        }
        Set<String> reported = new HashSet<>();
        reports.values().forEach(tests -> reported.addAll(tests.keySet()));
        for (var inTask : inventory.entrySet()) {
            String task = inTask.getKey();
            SortedMap<String, TestCounts> ofTask = reports.getOrDefault(task, new TreeMap<>());
            for (var known : inTask.getValue().entrySet()) {
                String test = known.getKey();
                TestCounts now = ofTask.get(test);
                if (now == null) {
                    if (reported.contains(test)
                            || selection.selectedTests().getOrDefault(task, new TreeSet<>()).contains(test)) {
                        return test + " of the baseline did not run in " + task;
                    }
                    continue;
                }
                for (var ofClass : known.getValue().methods().entrySet()) {
                    for (var method : ofClass.getValue().entrySet()) {
                        int ran = count(now.methods(), ofClass.getKey(), method.getKey());
                        if (ran < method.getValue()) {
                            return ofClass.getKey() + " ran '" + method.getKey() + "' " + ran + " times in " + task
                                    + " and " + method.getValue() + " times in the baseline";
                        }
                    }
                }
            }
        }
        return shared.lost();
    }

    private static int count(SortedMap<String, SortedMap<String, Integer>> methods, String reportedClass,
            String method) {
        return methods.getOrDefault(reportedClass, new TreeMap<>()).getOrDefault(method, 0);
    }

    private boolean sourceChanged(String test) {
        // An unknown source may have changed.
        return TestFamily.members(test, input.head()).values().stream().map(ClassInfo::sourceFile)
                .anyMatch(source -> source == null || selection.changedFiles().contains(source));
    }

    /**
     * True if the source of the test, of a nested class, or of a base class changed in a way that can remove tests.
     * Those edits are known by path; an append-only edit cannot explain a missing test.
     * Neither can a class whose source is unknown.
     */
    private boolean mayLoseTests(String test) {
        if (selection.baseCommit() == null) {
            // The plan could not compare the sources with those of the baseline, so no edit is known.
            return false;
        }
        Set<String> editedSources = new HashSet<>();
        if (input.plan().appendOnlyEnforced()) {
            selection.escalations().stream().filter(reason -> reason.code().equals("TEST_WEAKENED"))
                    .forEach(reason -> editedSources.add(reason.subject()));
        } else {
            selection.changedFiles().forEach(path -> editedSources.add(NodeIds.fileNode(path)));
        }
        return TestFamily.members(test, input.head()).values().stream().map(ClassInfo::sourceFile)
                .filter(Objects::nonNull).map(NodeIds::fileNode).anyMatch(editedSources::contains);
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

    private SortedMap<String, SortedSet<String>> missedFailures() {
        SortedMap<String, SortedSet<String>> missed = new TreeMap<>();
        if (selection.naturalDecision() != Decision.SCOPED || selection.decision() != Decision.FULL) {
            return missed;
        }
        input.reports().forEach((task, reports) -> {
            SortedSet<String> failed = new TreeSet<>();
            reports.forEach((test, counts) -> {
                if (counts.failed() > 0) {
                    failed.add(test);
                }
            });
            failed.removeAll(selection.wouldSelect().getOrDefault(task, new TreeSet<>()));
            failed.removeAll(input.infrastructureFailures());
            if (!failed.isEmpty() && input.plan().planId().equals(input.executions().get(task))) {
                missed.put(task, failed);
            }
        });
        return missed;
    }

    /**
     * The tasks of the baseline whose results say what a task has to show. That is the task itself. The baseline does
     * not know a task that was renamed since, and its tests must not get lost with the name: such a task is compared
     * with every task of the baseline that the plan does not have any more. Empty if there is nothing to compare
     * with, as for a task that was added.
     */
    private List<String> baselineTasks(String task) {
        if (input.baseline() == null) {
            return List.of();
        }
        Set<String> recorded = input.baseline().inventory().keySet();
        return recorded.contains(task) ? List.of(task)
                : recorded.stream().filter(known -> !selection.selectedTests().containsKey(known)).toList();
    }

    /** What the baseline counted for a class of its own, in each task that {@code task} is compared with. */
    private List<TestCounts> baselineCounts(String task, String test) {
        return baselineTasks(task).stream().map(known -> inventory.get(known).get(test)).filter(Objects::nonNull)
                .toList();
    }

    /** Whether the baseline has results of the class, of its own or not, in a task that {@code task} is compared with. */
    private boolean inBaseline(String task, String test) {
        SortedMap<String, SortedMap<String, TestCounts>> all = input.baseline().inventory();
        return baselineTasks(task).stream().anyMatch(known -> all.get(known).containsKey(test));
    }

    private void problem(String code, String subject, String message) {
        problems.add(new Reason(code, subject, message, List.of()));
    }
}
