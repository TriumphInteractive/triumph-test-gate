package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.receipt.BaselineExpectation.Expected;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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
    private final ReportOwners owners;
    /** {@code null} without a baseline. */
    private final BaselineExpectation expectation;
    private final List<Reason> problems = new ArrayList<>();
    private final SortedSet<String> notices = new TreeSet<>();
    /** Empty if no test of the baseline is missing; {@code null} until it is needed. */
    private Optional<String> lostTest;

    private RunVerifier(RunInput input) {
        this.input = input;
        this.selection = input.plan().selection();
        // The same as for reading the reports: the selected classes are the ones that can have run.
        this.owners = new ReportOwners(input.head(), selection.selectedTests());
        this.expectation = input.baseline() == null ? null
                : new BaselineExpectation(input.baseline().inventory(), owners);
    }

    public static Result verify(RunInput input) {
        return new RunVerifier(input).verify();
    }

    private Result verify() {
        boolean sameSources = checkInputs();
        checkMarkers();
        checkExecution();
        input.reports().forEach((task, reports) -> reports.forEach(
                (test, counts) -> checkResult(task, test, counts)));
        checkTestsWithoutResult();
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
                    } else {
                        String why = missingResult(task, test);
                        if (why != null) {
                            problem("TEST_NOT_EXECUTED", test, test + " was selected for " + task
                                    + " but did not run." + why);
                        }
                    }
                } else if (executed(task, test) && expectedIn(task, test) && !excludedFrom(task, test)) {
                    String missing = missingRun(task, test);
                    if (missing != null) {
                        problem("TEST_NOT_EXECUTED", test, test + " was selected for " + task + " and has no result "
                                + "of its own. " + missing);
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
     * either only has to run in some other task.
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
        if (baselineCounts(task, test).isEmpty()) {
            return "";
        }
        if (selection.baseCommit() == null) {
            return withoutComparison();
        }
        if (input.head().tests().values().stream().noneMatch(tests -> tests.contains(test))) {
            return " The baseline has results of it, the graph finds no test in it any more, and the plan names no "
                    + "edit of its sources that explains that. Restore its tests, or delete the class.";
        }
        if (!mayLoseTests(test)) {
            return "";
        }
        String start = " The plan names an edit of its sources, which explains a class whose tests run in another test "
                + "task now. But ";
        List<String> others = input.reports().keySet().stream().filter(other -> currentResult(other, test)).toList();
        if (others.isEmpty()) {
            return start + "no other task has a result of it.";
        }
        TestCounts now = TestCounts.sum(others.stream().map(other -> input.reports().get(other).get(test)).toList());
        List<TestCounts> recorded = new ArrayList<>();
        input.baseline().inventory().forEach((known, tests) -> {
            if (tests.containsKey(test)) {
                recorded.add(expectation.of(known, others, test, now).counts());
            }
        });
        TestCounts before = TestCounts.sum(recorded);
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

    /**
     * A class with nothing but the results of a nested class that it shares with other classes: nothing says that it
     * ran, unless there is at least one result for each selected class that runs the nested class.
     *
     * @return the end of a message, or {@code null} if nothing is missing
     */
    private String missingRun(String task, String test) {
        TestCounts counts = input.reports().get(task).get(test);
        SortedSet<String> reportedClasses = new TreeSet<>(counts.methods().keySet());
        reportedClasses.addAll(counts.skippedMethods().keySet());
        String missing = null;
        for (String reportedClass : reportedClasses) {
            int results = Stream.of(counts.methods(), counts.skippedMethods())
                    .flatMap(methods -> methods.getOrDefault(reportedClass, new TreeMap<>()).values().stream())
                    .mapToInt(Integer::intValue).sum();
            SortedSet<String> sharing = owners.of(task, reportedClass);
            long expected = sharing.stream().filter(other -> expectedIn(task, other)).count();
            if (results > 0 && (sharing.size() == 1 || results >= expected)) {
                return null;
            }
            if (results > 0) {
                missing = reportedClass + " has " + results + " results in " + task + ", and " + expected
                        + " selected classes run it: " + String.join(", ", sharing) + ".";
            }
        }
        return missing;
    }

    private boolean executed(String task, String test) {
        SortedMap<String, TestCounts> reports = input.reports().get(task);
        return reports != null && reports.containsKey(test) && reports.get(test).tests() > 0;
    }

    private void checkResult(String task, String test, TestCounts counts) {
        if (counts.failed() > 0) {
            problem("TEST_FAILED", test, test + " failed in " + task + ".");
        }
        if (input.baseline() == null) {
            return;
        }
        List<Expected> known = baselineTasks(task).stream()
                .map(recorded -> expectation.of(recorded, List.of(task), test, counts)).filter(Objects::nonNull).toList();
        if (known.isEmpty()) {
            // A class that came from another task was skipped there, or was not.
            List<TestCounts> elsewhere = countsOfLostTasks(test);
            if (elsewhere.isEmpty() && !baselineTasks(task).isEmpty()) {
                checkSkips(task, test, counts, null);
            }
            elsewhere.forEach(before -> checkSkips(task, test, counts, before));
        }
        known.forEach(before -> {
            checkSkips(task, test, counts, before.counts());
            checkCounts(test, counts, "in " + task, before, "in the baseline");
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
        input.baseline().inventory().forEach((task, tests) -> tests.forEach((test, before) -> {
            boolean compared = input.reports().keySet().stream().anyMatch(other ->
                    currentResult(other, test) && baselineTasks(other).contains(task));
            if (compared || expectedIn(task, test)) {
                return;
            }
            List<String> others = input.reports().keySet().stream()
                    .filter(other -> currentResult(other, test)).toList();
            boolean moved = input.head().movedFrom(task, test);
            if (!others.isEmpty() && moved) {
                TestCounts elsewhere = TestCounts.sum(others.stream()
                        .map(other -> input.reports().get(other).get(test)).toList());
                checkCounts(test, elsewhere, "in the other tasks", expectation.of(task, others, test, elsewhere),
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

    /** What the baseline counted for a class in the tasks that do not have it as a test any more. */
    private List<TestCounts> countsOfLostTasks(String test) {
        List<TestCounts> counts = new ArrayList<>();
        input.baseline().inventory().forEach((task, tests) -> {
            if (tests.containsKey(test) && input.head().movedFrom(task, test)) {
                counts.add(tests.get(test));
            }
        });
        return counts;
    }

    /** @param before what the baseline counted for the class, or {@code null} */
    private void checkSkips(String task, String test, TestCounts counts, TestCounts before) {
        counts.skippedMethods().forEach((reportedClass, methods) -> methods.forEach((method, now) -> {
            int then = before == null ? 0 : count(before.skippedMethods(), reportedClass, method);
            if (now > then) {
                checkNewSkip(task, test, reportedClass + " skipped '" + method + "' " + now + " times in " + task,
                        then, knownToBaseline(reportedClass, method));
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
    private void checkCounts(String test, TestCounts counts, String where, Expected expected, String origin) {
        if (mayLoseTests(test)) {
            return;
        }
        TestCounts before = expected.counts();
        before.methods().forEach((reportedClass, methods) -> methods.forEach((method, then) -> {
            int now = count(counts.methods(), reportedClass, method);
            if (now < then) {
                problem("FEWER_TESTS", test, reportedClass + " ran '" + method + "' " + now + " times " + where
                        + ", and " + then + " times " + origin + (expected.scaled().contains(reportedClass)
                                ? ", counting only the classes that still run it." : ".") + withoutComparison());
            }
        }));
        expected.inexact().forEach(reportedClass -> notices.add("The baseline counted the tests of " + reportedClass
                + " for several classes together, and not all of them run it any more. Its tests do not divide evenly "
                + "among them, so a test of it that is missing in this run can go unnoticed."));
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
     */
    private void checkNewSkip(String task, String test, String skip, int then, boolean known) {
        if (lostTest == null) {
            lostTest = Optional.ofNullable(lostTest());
        }
        if (!known && lostTest.isEmpty()) {
            notices.add(skip + ". The baseline does not know this test, and every test that it knows is still there, "
                    + "so the skip takes nothing away.");
        } else {
            problem("NEW_SKIP", test, skip + ", and " + then + " times in the baseline." + (known ? ""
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
        Set<String> reported = new HashSet<>();
        input.reports().values().forEach(reports -> reported.addAll(reports.keySet()));
        for (var inTask : input.baseline().inventory().entrySet()) {
            String task = inTask.getKey();
            SortedMap<String, TestCounts> reports = input.reports().getOrDefault(task, new TreeMap<>());
            for (var known : inTask.getValue().entrySet()) {
                String test = known.getKey();
                TestCounts now = reports.get(test);
                if (!headTests.contains(test)) {
                    return test + " of the baseline is not a test class any more";
                }
                if (now == null) {
                    if (reported.contains(test)
                            || selection.selectedTests().getOrDefault(task, new TreeSet<>()).contains(test)) {
                        return test + " of the baseline did not run in " + task;
                    }
                    continue;
                }
                for (var ofClass : expectation.of(task, List.of(task), test, now).counts().methods().entrySet()) {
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
        return null;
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

    /** What the baseline counted for a class, in each task that {@code task} is compared with. */
    private List<TestCounts> baselineCounts(String task, String test) {
        return baselineTasks(task).stream().map(known -> input.baseline().inventory().get(known).get(test))
                .filter(Objects::nonNull).toList();
    }

    private void problem(String code, String subject, String message) {
        problems.add(new Reason(code, subject, message, List.of()));
    }
}
