package com.triumphinteractive.testgate.core.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.Ledger;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.ChangedFile;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.LibraryAnnotations;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Selected small projects with all combinations of results for each shape: one or two classes, one or two tests,
 * and up to three test tasks, one of them new. Each test runs, is skipped, or is absent in each task, before and after.
 *
 * <p>{@link #mustFail} says what the check has to say, from the definition and not from the product: a run fails if a
 * test that ran before runs less often now, over all tasks together, and the change did not remove exactly that test.
 * The verdict of the product has to be the same for each project.
 */
class OwedTestsModelTest {

    private enum State {
        ABSENT, RUN, SKIPPED
    }

    /** What the commit does. All of them can happen while results come, go, and move between tasks. */
    private enum Change {
        /** Only the build script changes, so the plan names no edit of a class. */
        BUILD_SCRIPT,
        /** An edit of the first class that removes no test, such as another tag or a condition. */
        EDIT,
        REMOVE_B,
        DELETE,
        RENAME,
        RENAME_AND_REMOVE_B,
        /** The first class becomes abstract, and the second one inherits its tests. */
        ABSTRACT,
        ABSTRACT_AND_REMOVE_B,
        /** The first class moves from the source set of the first task to that of the last one. */
        MOVE;

        boolean renames() {
            return this == RENAME || this == RENAME_AND_REMOVE_B;
        }

        boolean makesAbstract() {
            return this == ABSTRACT || this == ABSTRACT_AND_REMOVE_B;
        }

        boolean removes(int test) {
            return test == 1 && (this == REMOVE_B || this == RENAME_AND_REMOVE_B || this == ABSTRACT_AND_REMOVE_B);
        }
    }

    private enum Second {
        NONE,
        /** Extends the first class, so it has the same tests. */
        HEIR,
        /** Has tests with the same names, and nothing else in common. */
        NEIGHBOUR
    }

    /**
     * @param nested whether the tests are in a nested class, which the reports name for each class that inherits it
     */
    private record Project(Change change, Second second, boolean nested, int tests, int knownTasks, boolean newTask) {

        int classes() {
            return second == Second.NONE ? 1 : 2;
        }

        int tasksNow() {
            return knownTasks + (newTask ? 1 : 0);
        }
    }

    private static final String[] TASKS = {":test", ":integrationTest", ":slowTest"};
    private static final String[] TESTS = {"a()", "b()"};

    /** The task with this index now; the new one is always the last name. */
    private static String task(Project project, int index) {
        return index < project.knownTasks() ? TASKS[index] : TASKS[2];
    }

    /** Results by class, task, and test. */
    private static State[][][] states(long number, int classes, int tasks, int tests) {
        State[][][] states = new State[classes][tasks][tests];
        long rest = number;
        for (State[][] ofClass : states) {
            for (State[] ofTask : ofClass) {
                for (int test = 0; test < tests; test++) {
                    ofTask[test] = State.values()[(int) (rest % 3)];
                    rest /= 3;
                }
            }
        }
        return states;
    }

    private static int count(State[][] ofClass, int test, State wanted) {
        int count = 0;
        for (State[] ofTask : ofClass) {
            if (ofTask[test] == wanted) {
                count++;
            }
        }
        return count;
    }

    private static int total(State[][] ofClass, int tests) {
        int total = 0;
        for (int test = 0; test < tests; test++) {
            total += count(ofClass, test, State.RUN) + count(ofClass, test, State.SKIPPED);
        }
        return total;
    }

    /** Results that no such project can have. */
    private static boolean impossible(Project project, State[][][] before, State[][][] after) {
        Change change = project.change();
        for (int test = 0; test < project.tests(); test++) {
            boolean inherits = project.second() == Second.HEIR;
            for (int ofClass = 0; ofClass < project.classes(); ofClass++) {
                if (change.removes(test) && (ofClass == 0 || inherits)
                        && total(after[ofClass], project.tests()) != total(after[ofClass], 1)) {
                    return true;
                }
            }
        }
        if ((change == Change.DELETE || change.makesAbstract()) && total(after[0], project.tests()) > 0) {
            return true;
        }
        if (change == Change.MOVE) {
            for (int task = 0; task < after[0].length; task++) {
                State[][] was = task > 0 && task < before[0].length ? new State[][] {before[0][task]} : new State[0][];
                State[][] is = task < after[0].length - 1 ? new State[][] {after[0][task]} : new State[0][];
                if (total(was, project.tests()) + total(is, project.tests()) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The definition. It knows what the change did, which the product has to find out. */
    private static boolean mustFail(Project project, State[][][] before, State[][][] after) {
        Change change = project.change();
        boolean heir = project.second() == Second.HEIR;
        boolean historyLost = change == Change.DELETE || change.renames();
        for (int ofClass = 0; ofClass < project.classes(); ofClass++) {
            boolean first = ofClass == 0;
            boolean stays = !first || change != Change.DELETE && !change.makesAbstract();
            // A test class has to show some result.
            if (stays && total(after[ofClass], project.tests()) == 0) {
                return true;
            }
            boolean named = change != Change.BUILD_SCRIPT && (first || heir);
            if (!named && total(before[ofClass], project.tests()) > total(after[ofClass], project.tests())) {
                return true;
            }
            for (int test = 0; test < project.tests(); test++) {
                int ranBefore = count(before[ofClass], test, State.RUN);
                State[][] now = first && change.makesAbstract() ? after[1] : after[ofClass];
                boolean replaced = historyLost && (first || heir && project.nested());
                int runsNow = replaced ? 0 : count(now, test, State.RUN);
                boolean removed = replaced || change.removes(test) && (first || heir);
                if (runsNow < ranBefore && !removed) {
                    return true;
                }
                if (!stays || count(after[ofClass], test, State.SKIPPED) == 0) {
                    continue;
                }
                if (!replaced && ranBefore > 0 && skipsMore(before[ofClass], after[ofClass], test)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Every execution is still there, and the test is skipped next to it. That is no loss in a task that is new, or if
     * the skip was in another task before.
     */
    private static boolean skipsMore(State[][] before, State[][] after, int test) {
        int more = 0;
        for (int task = 0; task < before.length; task++) {
            more += (after[task][test] == State.SKIPPED ? 1 : 0) - (before[task][test] == State.SKIPPED ? 1 : 0);
        }
        return more > 0;
    }

    private static final String FIRST_SOURCE = "src/test/java/p/ATest.java";
    private static final String RENAMED_SOURCE = "src/test/java/p/NTest.java";
    private static final String SECOND_SOURCE = "src/test/java/p/BTest.java";
    private static final String MOVED_SOURCE = "src/other/java/p/ATest.java";

    private static List<Reason> verify(Project project, State[][][] before, State[][][] after) {
        Change change = project.change();
        String firstName = change.renames() ? "p.NTest" : "p.ATest";
        String firstSource = change.renames() ? RENAMED_SOURCE : change == Change.MOVE ? MOVED_SOURCE : FIRST_SOURCE;
        boolean heir = project.second() == Second.HEIR;
        GraphFixture graph = new GraphFixture();
        List<String> methods = new ArrayList<>();
        for (int test = 0; test < project.tests(); test++) {
            if (!change.removes(test)) {
                methods.add(TESTS[test] + "V=1");
            }
        }
        if (change != Change.DELETE) {
            declare(graph, firstName, firstSource, project.nested(), methods);
        }
        if (change.makesAbstract()) {
            graph.makeAbstract("p/ATest");
        }
        if (project.second() == Second.HEIR) {
            graph.put("p/BTest", SECOND_SOURCE, true).supertypes("p/BTest", firstName.replace('.', '/'));
        } else if (project.second() == Second.NEIGHBOUR) {
            declare(graph, "p.BTest", SECOND_SOURCE, project.nested(),
                    List.of("a()V=1", "b()V=1").subList(0, project.tests()));
        }

        SortedMap<String, SortedSet<String>> expected = new TreeMap<>();
        for (int task = 0; task < project.tasksNow(); task++) {
            SortedSet<String> inTask = new TreeSet<>();
            boolean firstIsHere = change != Change.MOVE || task == project.tasksNow() - 1;
            if (change != Change.DELETE && !change.makesAbstract() && firstIsHere) {
                inTask.add(firstName);
            }
            if (project.second() != Second.NONE) {
                inTask.add("p.BTest");
            }
            expected.put(task(project, task), inTask);
            graph.tests.put(task(project, task), new TreeSet<>(inTask));
        }

        List<Reason> escalations = new ArrayList<>();
        List<String> changedFiles = new ArrayList<>();
        if (change != Change.BUILD_SCRIPT) {
            escalations.add(new Reason("TEST_WEAKENED", "file:" + FIRST_SOURCE, "", List.of()));
            changedFiles.add(FIRST_SOURCE);
            if (!firstSource.equals(FIRST_SOURCE)) {
                changedFiles.add(firstSource);
            }
            if (heir && change.renames()) {
                escalations.add(new Reason("TEST_WEAKENED", "file:" + SECOND_SOURCE, "", List.of()));
                changedFiles.add(SECOND_SOURCE);
            }
        }
        Selection selection = new Selection(Decision.FULL, Decision.FULL, "b", "h", false,
                changedFiles.stream().sorted().toList(), escalations, expected, expected, new TreeMap<>(),
                new TreeMap<>(), List.of());
        String sources = SourcesDigest.of(new TreeMap<>());
        SelectionDocument plan = new SelectionDocument(selection, RunVerifierTest.runnable(selection), "plan",
                "authoritative", null, "g", "c", "bg", true, new TreeMap<>(), BodyChanges.RECORDED, new TreeMap<>(),
                new TreeMap<>(), "app", sources, new TreeMap<>(), "sha256");
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(), new TreeSet<>(), counts(project, before, "p.ATest"), new TreeMap<>());
        SortedMap<String, String> markers = new TreeMap<>();
        expected.keySet().forEach(task -> markers.put(task, "plan"));
        GraphFixture base = new GraphFixture();
        declare(base, "p.ATest", FIRST_SOURCE, project.nested(), List.of("a()V=1", "b()V=1"));
        if (heir) {
            base.put("p/BTest", SECOND_SOURCE, true).supertypes("p/BTest", "p/ATest");
        }
        return RunVerifier.verify(new RunInput(plan, "app", new WorkingTree("h", false, List.of(), new TreeMap<>()),
                sources, new TreeMap<>(), "sha256", graph.data(null), "g", base.data(null), baseline,
                "c", new TreeMap<>(), markers,
                counts(project, after, firstName), new TreeSet<>(), false)).problems();
    }

    private static void declare(GraphFixture graph, String name, String source, boolean nested, List<String> methods) {
        String[] tests = methods.toArray(String[]::new);
        String type = name.replace('.', '/');
        if (nested) {
            graph.put(type, source, true).put(type + "$Cases", source, true, tests)
                    .annotate(type + "$Cases", "org/junit/jupiter/api/Test", "org/junit/jupiter/api/Nested");
        } else {
            graph.put(type, source, true, tests).annotate(type, "org/junit/jupiter/api/Test");
        }
    }

    private static SortedMap<String, SortedMap<String, TestCounts>> counts(Project project, State[][][] states,
            String firstName) {
        SortedMap<String, SortedMap<String, TestCounts>> counts = new TreeMap<>();
        for (int ofClass = 0; ofClass < states.length; ofClass++) {
            String test = ofClass == 0 ? firstName : "p.BTest";
            String declaring = ofClass == 0 || project.second() == Second.HEIR ? firstName : "p.BTest";
            String reported = project.nested() ? declaring + "$Cases" : test;
            for (int task = 0; task < states[ofClass].length; task++) {
                SortedMap<String, TestCounts> inTask = counts.computeIfAbsent(task(project, task),
                        key -> new TreeMap<>());
                SortedMap<String, Integer> run = new TreeMap<>();
                SortedMap<String, Integer> skipped = new TreeMap<>();
                for (int i = 0; i < states[ofClass][task].length; i++) {
                    switch (states[ofClass][task][i]) {
                        case RUN -> run.put(TESTS[i], 1);
                        case SKIPPED -> skipped.put(TESTS[i], 1);
                        case ABSENT -> { }
                    }
                }
                if (run.size() + skipped.size() > 0) {
                    inTask.put(test, new TestCounts(run.size() + skipped.size(), skipped.size(), 0,
                            run.isEmpty() ? new TreeMap<>() : new TreeMap<>(Map.of(reported, run)),
                            skipped.isEmpty() ? new TreeMap<>() : new TreeMap<>(Map.of(reported, skipped))));
                }
            }
        }
        return counts;
    }

    private static List<Project> projects(Change change) {
        List<Project> projects = new ArrayList<>();
        for (boolean nested : new boolean[] {false, true}) {
            for (Second second : Second.values()) {
                if (change.makesAbstract() && second != Second.HEIR
                        || (change == Change.DELETE || change == Change.MOVE || change == Change.RENAME_AND_REMOVE_B)
                                && second == Second.HEIR) {
                    continue;
                }
                projects.add(new Project(change, second, nested, 1, 1, true));
                projects.add(new Project(change, second, nested, 2, 1, false));
                projects.add(new Project(change, second, nested, 1, 2, false));
                if (second == Second.NONE) {
                    projects.add(new Project(change, second, nested, 1, 2, true));
                    projects.add(new Project(change, second, nested, 2, 1, true));
                    projects.add(new Project(change, second, nested, 2, 2, false));
                }
            }
        }
        return projects;
    }

    @ParameterizedTest
    @EnumSource(Change.class)
    void verdictIsTheOneOfTheDefinition(Change change) {
        int passed = 0;
        int failed = 0;
        for (Project project : projects(change)) {
            long befores = power(project.classes() * project.knownTasks() * project.tests());
            long afters = power(project.classes() * project.tasksNow() * project.tests());
            for (long from = 0; from < befores; from++) {
                State[][][] before = states(from, project.classes(), project.knownTasks(), project.tests());
                for (long to = 0; to < afters; to++) {
                    State[][][] after = states(to, project.classes(), project.tasksNow(), project.tests());
                    if (impossible(project, before, after)) {
                        continue;
                    }
                    boolean expected = mustFail(project, before, after);
                    List<Reason> problems = verify(project, before, after);
                    assertEquals(expected, !problems.isEmpty(), () -> project + "\nbefore "
                            + Arrays.deepToString(before) + "\nafter " + Arrays.deepToString(after)
                            + "\n" + problems);
                    if (expected) {
                        failed++;
                    } else {
                        passed++;
                    }
                }
            }
        }
        assertTrue(passed > 1000 && failed > 1000, passed + " projects pass and " + failed + " fail");
    }

    private static long power(int exponent) {
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= 3;
        }
        return result;
    }

    /** Counts chosen before any reports are written. The oracle compares these integers alone. */
    private record Calls(int first, int second, TestCounts results) {
    }

    /** Both methods have the same display. A later run can change that display for both at once. */
    private static List<Calls> calls(Path directory, String display) throws Exception {
        List<Calls> cases = new ArrayList<>();
        Path owners = directory.resolve("owners.json");
        List<String> chain = List.of("p.ATest");
        for (int first = 0; first <= 3; first++) {
            for (int second = 0; second <= 3; second++) {
                String row = "<testcase classname='p.ATest' name='" + display + "'/>";
                Files.writeString(directory.resolve("TEST-p.ATest.xml"), "<testsuite name='p.ATest'>"
                        + row.repeat(first + second) + "</testsuite>");
                new Ledger().tests(chain, display, "charge(int)", first, 0, 0)
                        .tests(chain, display, "refund(int)", second, 0, 0).write(owners, ":test", "plan");
                TestCounts results = TestOwners.results(":test", directory, owners, "plan").get("p.ATest");
                cases.add(new Calls(first, second, results));
            }
        }
        return cases;
    }

    private static TestCounts result(String reported, String... names) {
        SortedMap<String, Integer> counts = new TreeMap<>();
        for (String name : names) {
            counts.merge(name, 1, Integer::sum);
        }
        return new TestCounts(names.length, 0, 0, new TreeMap<>(Map.of(reported, counts)), new TreeMap<>());
    }

    /** The examples choose which declarations and runs survive independently of the graph lookup. */
    @Test
    void engineDescriptorsFollowTheChangedMember() {
        GraphFixture base = new GraphFixture().test(":test", "p/ATest").put("p/ATest", FIRST_SOURCE, true,
                "rule(Ljava/lang/Object;)V=1", "row()V=2", "keep()V=3").fields("p/ATest", "field");
        TestCounts before = result("p.ATest", "rule", "field", "row[first]", "row[second]", "keep");
        for (boolean keepRule : List.of(true, false)) {
            for (boolean keepField : List.of(true, false)) {
                GraphFixture after = base.copy();
                if (!keepRule) {
                    after.put("p/ATest", FIRST_SOURCE, true, "row()V=2", "keep()V=3");
                }
                after.fields("p/ATest", keepField ? new String[] {"field"} : new String[0]);
                for (boolean keepRows : List.of(true, false)) {
                    TestCounts now = keepRows ? result("p.ATest", "row[changed]", "keep()") : result("p.ATest", "keep()");
                    assertAccount(!keepRule && !keepField && keepRows, base, after, before, Map.of("p.ATest", now));
                }
            }
        }
        GraphFixture overloaded = base.copy().put("p/ATest", FIRST_SOURCE, true, "keep()V=3", "keep(I)V=4");
        assertAccount(false, overloaded, overloaded, result("p.ATest", "keep"),
                Map.of("p.ATest", result("p.ATest", "keep()")));
    }

    private static TestCounts specification(String spec, String... executed) {
        return new TestCounts(executed.length + 1, 1, 0, result(spec, executed).methods(),
                new TreeMap<>(Map.of(spec, new TreeMap<>(Map.of("ignored feature", 1)))));
    }

    @Test
    void renamedSpecificationKeepsAnOldSkipAndAnAbstractOneCanDropAFeature() {
        GraphFixture original = new GraphFixture().test(":test", "p/ATest")
                .features("p/ATest", "kept feature", "removed feature", "ignored feature");
        TestCounts recorded = specification("p.ATest", "kept feature", "removed feature");
        GraphFixture renamed = new GraphFixture().test(":test", "p/BTest")
                .features("p/BTest", "kept feature", "removed feature", "ignored feature");
        assertAccount(true, original, renamed, recorded,
                Map.of("p.BTest", specification("p.BTest", "kept feature", "removed feature")));

        GraphFixture inherited = original.copy().makeAbstract("p/ATest").test(":test", "p/BTest")
                .supertypes("p/BTest", "p/ATest");
        inherited.tests.get(":test").remove("p.ATest");
        Map<String, TestCounts> runs = Map.of("p.BTest", specification("p.BTest", "kept feature"));
        assertAccount(false, original, inherited, recorded, runs);
        assertAccount(true, original, inherited.features("p/ATest", "kept feature", "ignored feature"), recorded, runs);
    }

    @Test
    void removingARunnerLeavesTheLastConcreteMemberDue() {
        GraphFixture base = new GraphFixture().test(":test", "p/ATest").test(":test", "p/BTest")
                .edge("class:p/ATest", "class:p/BTest", "suiteMember");
        TestCounts member = result("p.BTest", "test()");
        GraphFixture deleted = base.copy().remove("p/ATest");
        assertAccount(false, base, deleted, member, Map.of());
        assertAccount(true, base, deleted, member, Map.of("p.BTest", member));
        assertAccount(true, base, deleted.copy().remove("p/BTest"), member, Map.of());

        GraphFixture inherited = new GraphFixture().test(":test", "p/ATest")
                .put("p/Base", "src/test/java/p/Base.java", true, "check()V=1")
                .supertypes("p/ATest", "p/Base");
        TestCounts tests = result("p.ATest", "check()", "test()");
        Map<String, TestCounts> own = Map.of("p.ATest", result("p.ATest", "test()"));
        assertAccount(false, inherited, inherited, tests, own);
        assertAccount(true, inherited, inherited.copy().supertypes("p/ATest", "java/lang/Object"), tests, own);

        GraphFixture custom = new GraphFixture().put("p/ATest", FIRST_SOURCE, true);
        custom.tests.put(":unit", GraphFixture.set());
        assertAccount(false, custom, custom, result("p.ATest", "opaque"), Map.of());
    }

    @Test
    void aNonVoidMethodStillExistsAfterOnlyItsReturnTypeChanges() {
        GraphFixture base = new GraphFixture().test(":test", "p/ATest").put("p/ATest", FIRST_SOURCE, true,
                "check(I)Ljava/lang/String;=1", "other()V=1");
        TestCounts before = result("p.ATest", "check(int)", "other()");
        Map<String, TestCounts> now = Map.of("p.ATest", result("p.ATest", "other()"));
        assertAccount(false, base, base.copy().put("p/ATest", FIRST_SOURCE, true, "check(I)I=2", "other()V=1"), before, now);
        assertAccount(true, base, base.copy().put("p/ATest", FIRST_SOURCE, true, "check(J)I=2", "other()V=1"), before, now);
    }

    @Test
    void aNestedSuiteMaySelectANestedMemberDirectlyOrThroughAnEnclosingClass() {
        for (String target : List.of("p/BTest", "p/BTest$Inner", "p/BTest$Inner$Cases")) {
            GraphFixture base = new GraphFixture().test(":test", "p/ATest").test(":test", "p/BTest")
                    .put("p/ATest$Suite", FIRST_SOURCE, true).put("p/BTest$Inner", SECOND_SOURCE, true)
                    .put("p/BTest$Inner$Cases", SECOND_SOURCE, true, "check()V=1")
                    .edge("class:p/ATest$Suite", "class:" + target, "suiteMember");
            TestCounts member = result("p.BTest$Inner$Cases", "check()");
            GraphFixture after = base.copy();
            after.edges.removeIf(edge -> edge.kind().equals("suiteMember"));
            Map<String, TestCounts> ran = Map.of("p.ATest", result("p.ATest", "test()"), "p.BTest", member);
            assertAccount(false, base, base, member, ran);
            assertAccount(true, base, after, member, ran);
            assertAccount(false, base, after, member, Map.of("p.ATest", result("p.ATest", "test()")));
        }
    }

    @Test
    void nestedCasesNeedOneRunnerAfterAnExplicitSuiteEdit() {
        String nested = "p.BTest$Cases";
        TestCounts member = result(nested, "check[0: (a)]");
        for (boolean indirect : List.of(false, true)) {
            String suite = indirect ? "p/Inner" : "p/ATest";
            GraphFixture base = new GraphFixture().test(":test", "p/ATest").test(":test", "p/BTest")
                    .put("p/BTest$Cases", SECOND_SOURCE, true, "check()V=1", "check(I)V=2")
                    .edge("class:" + suite, "class:p/BTest", "suiteMember");
            if (indirect) {
                base.put(suite, FIRST_SOURCE, true).edge("class:p/ATest", "class:" + suite, "suiteMember");
            }
            for (boolean removed : List.of(false, true)) {
                GraphFixture after = base.copy();
                if (removed) {
                    after.edges.removeIf(edge -> edge.target().equals("class:p/BTest") && edge.kind().equals("suiteMember"));
                }
                for (boolean standalone : List.of(false, true)) {
                    Map<String, TestCounts> ran = new TreeMap<>();
                    ran.put("p.ATest", result("p.ATest", "test()"));
                    if (standalone) {
                        ran.put("p.BTest", result(nested, "check[1: (b)]"));
                    }
                    assertAccount(removed && standalone, base, after, member, ran);
                }
            }
        }
    }

    @Test
    void nestedRowsNeedAnEditBeyondTheAbstractFlagOrDeletionOfTheirExactMethod() {
        String nested = "p.ATest$Cases";
        GraphFixture base = new GraphFixture().test(":test", "p/ATest")
                .put("p/ATest$Cases", FIRST_SOURCE, true, "check()V=1", "check(I)V=2")
                .fields("p/ATest$Cases", "check");
        TestCounts recorded = result(nested, "check[0]", "check[1]");
        GraphFixture inherited = base.copy().makeAbstract("p/ATest").test(":test", "p/BTest")
                .supertypes("p/BTest", "p/ATest");
        inherited.tests.get(":test").remove("p.ATest");
        Map<String, TestCounts> fewer = Map.of("p.BTest", result(nested, "check[0]"));
        Map<String, TestCounts> none = Map.of("p.BTest", result(nested, "check(int)"));
        assertAccount(false, base, inherited, recorded, fewer);
        assertAccount(true, base, inherited, recorded, Map.of("p.BTest", recorded));
        inherited.shape("p/ATest$Cases", "edited");
        assertAccount(true, base, inherited, recorded, fewer);
        assertAccount(false, base, inherited, recorded, none);
        inherited.put("p/ATest$Cases", FIRST_SOURCE, true, "check(I)V=2").fields("p/ATest$Cases", "check");
        assertAccount(true, base, inherited, recorded, none);
    }

    private static void assertAccount(boolean expected, GraphFixture before, GraphFixture after, TestCounts recorded,
            Map<String, TestCounts> ran) {
        String task = after.tests.containsKey(":unit") ? ":unit" : ":test";
        SortedMap<String, SortedSet<String>> selected = new TreeMap<>(Map.of(task, new TreeSet<>(ran.keySet())));
        Selection selection = new Selection(Decision.FULL, Decision.FULL, "b", "h", false, List.of(FIRST_SOURCE),
                List.of(new Reason("TEST_WEAKENED", "file:" + FIRST_SOURCE, "edit", List.of())),
                selected, selected, new TreeMap<>(), new TreeMap<>(), List.of());
        String sources = SourcesDigest.of(new TreeMap<>());
        SelectionDocument plan = new SelectionDocument(selection, RunVerifierTest.runnable(selection), "plan",
                "authoritative", null, "g", "c", "bg", true, new TreeMap<>(), BodyChanges.RECORDED, new TreeMap<>(),
                new TreeMap<>(), "app", sources, new TreeMap<>(), "sha256");
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(Map.of(":test", new TreeMap<>(Map.of("p.ATest", recorded)))), new TreeMap<>());
        RunVerifier.Result result = RunVerifier.verify(new RunInput(plan, "app",
                new WorkingTree("h", false, List.of(), new TreeMap<>()), sources, new TreeMap<>(), "sha256",
                after.data(null), "g", before.data("b"), baseline, "c", new TreeMap<>(),
                new TreeMap<>(Map.of(task, "plan")), new TreeMap<>(Map.of(task, new TreeMap<>(ran))),
                new TreeSet<>(), false));
        assertEquals(expected, result.passed(), () -> recorded + " -> " + ran + " " + result.problems());
    }

    private enum Layout {
        SCOPED, REMOVE_TASK, EXCLUDE_CLASS, UNKNOWN_SOURCE, RENAME_BOTH, EDIT, EDIT_REMOVE_TASK, EDIT_EXCLUDE_CLASS
    }

    @Test
    void selectionAndMethodCountsAgreeWithTheCalls(@TempDir Path directory) throws Exception {
        List<Calls> original = calls(directory, "same");
        List<Calls> changed = calls(directory, "other");
        for (Layout layout : Layout.values()) {
            boolean edit = layout == Layout.EDIT || layout == Layout.EDIT_REMOVE_TASK || layout == Layout.EDIT_EXCLUDE_CLASS;
            GraphFixture base = new GraphFixture();
            SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
            for (String task : List.of(":test", ":it")) {
                base.test(task, "p/ATest").put("p/ATest", layout == Layout.UNKNOWN_SOURCE ? null : FIRST_SOURCE,
                        true, "charge(I)V=1", "refund(I)V=1");
                // The edit cases start with two rows per method in each task.
                inventory.put(task, new TreeMap<>(Map.of("p.ATest", original.get(edit ? 10 : 5).results())));
            }
            base.test(":test", "p/BTest");
            TestCounts b = new TestCounts(1, 0, 0, new TreeMap<>(Map.of("p.BTest", new TreeMap<>(Map.of("test()", 1)))),
                    new TreeMap<>());
            inventory.get(":test").put("p.BTest", b);
            GraphFixture head = base.copy();
            SortedMap<String, String> edits = new TreeMap<>();
            boolean excluded = layout == Layout.EXCLUDE_CLASS || layout == Layout.UNKNOWN_SOURCE
                    || layout == Layout.EDIT_EXCLUDE_CLASS;
            boolean renamed = layout == Layout.RENAME_BOTH;
            if (excluded || renamed) {
                head.remove("p/ATest");
            }
            if (renamed) {
                head.remove("p/BTest").test(":test", "q/ATest").test(":test", "q/BTest");
                edits.put(FIRST_SOURCE, "deleted");
                edits.put(SECOND_SOURCE, "deleted");
            }
            if (edit) {
                edits.put(FIRST_SOURCE, "edited");
            }
            if (layout == Layout.REMOVE_TASK || layout == Layout.EDIT_REMOVE_TASK) {
                head.tests.remove(":it");
            }
            CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                    new TreeMap<>(Map.of("p.ATest", GraphFixture.set("p/ATest"), "p.BTest", GraphFixture.set("p/BTest"))),
                    new TreeSet<>(), inventory, new TreeMap<>());
            WorkingTree tree = new WorkingTree("h", false, edit
                    ? List.of(new ChangedFile(FIRST_SOURCE, ChangedFile.Status.MODIFIED)) : List.of(), new TreeMap<>());
            SelectionPolicy policy = new SelectionPolicy(List.of(), List.of(), true, BodyChanges.RECORDED,
                    layout == Layout.SCOPED ? GraphFixture.set("p.ATest") : new TreeSet<>(), new TreeMap<>(), p -> false,
                    p -> false, p -> false);
            Selection selection = ImpactSelector.select(new SelectionInput(baseline, base.data("b"), head.data(null),
                    List.of(), new TreeMap<>(), "b", tree, edits, true, policy, null, false, false,
                    new LibraryAnnotations(List.of())));
            assertEquals(layout == Layout.SCOPED ? Decision.SCOPED : Decision.FULL, selection.decision(), layout.name());
            if (layout == Layout.SCOPED) {
                assertEquals(Map.of(":test", GraphFixture.set("p.ATest"), ":it", GraphFixture.set("p.ATest")),
                        selection.selectedTests());
            }
            String sources = SourcesDigest.of(new TreeMap<>());
            SelectionDocument plan = new SelectionDocument(selection, RunVerifierTest.runnable(selection), "plan",
                    "authoritative", null, "g", "c", "bg", true, new TreeMap<>(), BodyChanges.RECORDED, new TreeMap<>(),
                    new TreeMap<>(), "app", sources, new TreeMap<>(), "sha256");
            SortedMap<String, String> markers = new TreeMap<>();
            head.tests.keySet().forEach(task -> markers.put(task, "plan"));
            for (Calls first : changed) {
                for (Calls second : original) {
                    SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
                    reports.put(":test", new TreeMap<>());
                    if (renamed) {
                        reports.get(":test").put("q.ATest", b);
                        reports.get(":test").put("q.BTest", b);
                    } else if (layout != Layout.SCOPED) {
                        reports.get(":test").put("p.BTest", b);
                    }
                    if (!renamed && !excluded && first.results() != null) {
                        reports.get(":test").put("p.ATest", first.results());
                    }
                    if ((layout == Layout.SCOPED || layout == Layout.EDIT) && second.results() != null) {
                        reports.put(":it", new TreeMap<>(Map.of("p.ATest", second.results())));
                    }
                    boolean enough = layout == Layout.SCOPED
                            ? first.first() + second.first() >= 2 && first.second() + second.second() >= 2
                            : first.first() >= 2 && first.second() >= 2;
                    // No one task in the edited cases can produce the four baseline rows of either method.
                    boolean expected = edit ? layout == Layout.EDIT && first.first() > 0 && second.first() > 0
                            && first.second() > 0 && second.second() > 0 : renamed || !excluded && enough;
                    RunVerifier.Result result = RunVerifier.verify(new RunInput(plan, "app", tree, sources,
                            new TreeMap<>(), "sha256", head.data(null), "g", base.data("b"), baseline, "c",
                            new TreeMap<>(), markers, reports, new TreeSet<>(), false));
                    assertEquals(expected, result.passed(), () -> layout + " " + first + " " + second + result.problems());
                }
            }
        }
    }
}
