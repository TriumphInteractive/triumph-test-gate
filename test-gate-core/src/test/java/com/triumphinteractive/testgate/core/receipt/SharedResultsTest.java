package com.triumphinteractive.testgate.core.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.ReportOwners;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The test classes inherit {@code p.Base$Cases}. They are written by a letter, {@code A} for {@code p.ATest}, and
 * {@code A+} if the class has a test of its own besides. As in a baseline and in the results of a run, the entry of
 * every class of a task lists the results of the nested class in that task.
 */
class SharedResultsTest {

    private static final String NESTED = "p.Base$Cases";
    private static final String FEWER = "FEWER_TESTS p.Base$Cases: ";

    private final GraphFixture graph = new GraphFixture().put("p/Base$Cases", "src/test/java/p/Base.java", true);
    private final SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>();
    private final SortedMap<String, SortedMap<String, TestCounts>> reports = new TreeMap<>();
    /** Test task to the classes that the plan expects a result of. */
    private final SortedMap<String, SortedSet<String>> expected = new TreeMap<>();
    private final Set<String> edited = new HashSet<>();
    /** Tasks whose results are those of another plan. */
    private final Set<String> stale = new HashSet<>();
    private boolean compared = true;

    private static String test(String letter) {
        return "p." + letter.replace("+", "") + "Test";
    }

    /**
     * @param own    the class that has a test of its own, or {@code null}
     * @param nested names of the nested class, with {@code ~} before a skipped one and a count after {@code *}:
     *               {@code inherited()}, {@code ~off()*2}
     */
    private static TestCounts counts(String own, String... nested) {
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>();
        SortedMap<String, SortedMap<String, Integer>> skippedMethods = new TreeMap<>();
        int tests = 0;
        int skipped = 0;
        if (own != null) {
            methods.computeIfAbsent(own, key -> new TreeMap<>()).put("one()", 1);
            tests++;
        }
        for (String entry : nested) {
            boolean skip = entry.startsWith("~");
            int star = entry.lastIndexOf('*');
            int count = star < 0 ? 1 : Integer.parseInt(entry.substring(star + 1));
            String name = entry.substring(skip ? 1 : 0, star < 0 ? entry.length() : star);
            (skip ? skippedMethods : methods).computeIfAbsent(NESTED, key -> new TreeMap<>()).put(name, count);
            tests += count;
            skipped += skip ? count : 0;
        }
        return new TestCounts(tests, skipped, 0, methods, skippedMethods);
    }

    private static void put(SortedMap<String, SortedMap<String, TestCounts>> entries, String task, String classes,
            String... nested) {
        SortedMap<String, TestCounts> ofTask = entries.computeIfAbsent(task, key -> new TreeMap<>());
        for (String letter : classes.split(" ")) {
            ofTask.put(test(letter), counts(letter.endsWith("+") ? test(letter) : null, nested));
        }
    }

    /** What the baseline has of a task. */
    private void before(String task, String classes, String... nested) {
        put(inventory, task, classes, nested);
    }

    /** The results of a task in this run, in place of earlier ones. */
    private void now(String task, String classes, String... nested) {
        reports.remove(task);
        put(reports, task, classes, nested);
    }

    /** The classes inherit the nested class at the head, and the plan expects a result of them in the task. */
    private void expect(String task, String classes) {
        for (String letter : classes.split(" ")) {
            graph.test(task, test(letter).replace('.', '/'));
            graph.edge(NodeIds.testNode(test(letter)), NodeIds.classNode("p/Base$Cases"), "test");
            expected.computeIfAbsent(task, key -> new TreeSet<>()).add(test(letter));
        }
    }

    private SharedResults check() {
        List<String> current = reports.keySet().stream().filter(task -> !stale.contains(task)).toList();
        return new SharedResults(inventory, reports, current, new ReportOwners(graph.data(null), expected),
                new SharedResults.Plan() {
                    @Override
                    public Collection<String> tasks() {
                        return expected.keySet();
                    }

                    @Override
                    public boolean expects(String task, String test) {
                        return expected.get(task).contains(test);
                    }

                    @Override
                    public boolean mayLoseTests(String className) {
                        return edited.contains(className);
                    }

                    @Override
                    public boolean compared() {
                        return compared;
                    }
                });
    }

    private List<String> problems() {
        return check().problems().stream()
                .map(problem -> problem.code() + " " + problem.subject() + ": " + problem.message()).toList();
    }

    private static String unequal(String name, int ran, int skipped) {
        return " In the baseline, 2 test classes together ran it " + ran + " times and skipped it " + skipped
                + " times, so not all of them equally often, and the classes are not the same now. A report names the "
                + "nested class and not the test class that ran a test, so the check takes it that a class which is "
                + "gone ran the test least and skipped it most, and that a new class runs it. If that is not so, "
                + "nothing is missing, and the reports cannot show it. Declare '" + name + "' in the test classes that "
                + "run it instead of in p.Base$Cases: a report names them.";
    }

    private static String notExecuted(String test, String evidence, String due) {
        return "TEST_NOT_EXECUTED " + test + ": " + test + " was selected and has no result of its own. It inherits "
                + "p.Base$Cases, whose results in :test " + evidence + ". Due now: " + due + ". If it did run, the "
                + "reports cannot show it: a test that is declared in " + test + " itself would.";
    }

    @Test
    void unchangedClassesAreComparedTaskByTask() {
        before(":a", "A+ B+", "inherited()*2");
        before(":b", "C+", "inherited()");
        expect(":a", "A B");
        expect(":b", "C");
        now(":a", "A+ B+", "inherited()*2");
        now(":b", "C+", "inherited()");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());
        assertEquals(List.of(), all.notices());
        assertNull(all.lost());

        // As many results as in the baseline, and one of them in the other task.
        now(":a", "A+ B+", "inherited()");
        now(":b", "C+", "inherited()*2");
        String missing = "p.Base$Cases ran 'inherited()' 1 times in :a, and 2 times in the baseline";
        assertEquals(List.of(FEWER + missing + "."), problems());
        assertEquals(missing, check().lost());
    }

    @Test
    void resultsOfATaskOfAnotherPlanDoNotCount() {
        before(":a", "A+", "inherited()");
        before(":b", "B+", "inherited()");
        expect(":a", "A");
        expect(":b", "B");
        now(":a", "A+", "inherited()");
        now(":b", "B+", "inherited()");
        assertEquals(List.of(), problems());
        stale.add(":b");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 0 times in :b, and 1 times in the baseline."),
                problems());
    }

    @Test
    void newClassOwesWhatEachClassOfTheBaselineRan() {
        before(":test", "A+ B+", "inherited()*2", "~off()*2");
        expect(":test", "A B C");
        now(":test", "A+ B+ C+", "inherited()*3", "~off()*3");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());

        String due = " for each test class that ran it in the baseline. Due now: p.ATest, p.BTest, p.CTest.";
        now(":test", "A+ B+ C+", "inherited()*2", "~off()*2");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 2 times in :test, and 1 times" + due,
                FEWER + "p.Base$Cases has 2 results of 'off()' in :test, and 1" + due), problems());
        assertEquals(List.of(), check().skips());

        // The new class skips what the others run.
        now(":test", "A+ B+ C+", "inherited()*2", "~inherited()", "~off()*3");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 2 times in :test, and 1 times" + due),
                problems());
        assertEquals(List.of(new SharedResults.Skip(NESTED, "inherited()",
                "p.Base$Cases skipped 'inherited()' 1 times in :test", "and 0 times" + due)), check().skips());
    }

    @Test
    void removedClassTakesItsRunsAlongIfThePlanComparedTheSources() {
        before(":test", "A+ B+ C+", "inherited()*3");
        expect(":test", "A B");
        now(":test", "A+ B+", "inherited()*2");
        assertEquals(List.of(), problems());
        compared = false;
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 2 times in :test, and 3 times in the baseline."),
                problems());

        compared = true;
        now(":test", "A+ B+", "inherited()");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 1 times in :test, and 1 times for each test class "
                + "that ran it in the baseline. Due now: p.ATest, p.BTest."), problems());
    }

    @Test
    void renamedClassOwesARunLikeTheOldOne() {
        before(":test", "A+ B+", "inherited()*2");
        expect(":test", "A R");
        now(":test", "A+ R+", "inherited()*2");
        assertEquals(List.of(), problems());
        now(":test", "A+ R+", "inherited()");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 1 times in :test, and 1 times for each test class "
                + "that ran it in the baseline. Due now: p.ATest, p.RTest."), problems());
    }

    @Test
    void classOfTwoTasksOwesARunInEachOfThem() {
        before(":a", "A+", "inherited()");
        before(":b", "A+", "inherited()");
        expect(":a", "A B");
        expect(":b", "A");
        now(":a", "A+ B+", "inherited()*2");
        now(":b", "A+", "inherited()");
        assertEquals(List.of(), problems());
        now(":b", "A+");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 2 times in :a and :b together, and 1 times for "
                + "each test class that ran it in the baseline. Due now: p.ATest (2 tasks), p.BTest."), problems());
    }

    /** No class is new or gone, so the sums are compared, whatever each class ran. */
    @Test
    void classThatMovesToAnotherTaskNeedsNoEqualRuns() {
        before(":a", "A+ B+", "[1] x*3", "~off()*2");
        expect(":a", "A B");
        expect(":b", "B");
        edited.add("p.BTest");
        now(":a", "A+", "[1] x", "~off()");
        now(":b", "B+", "[1] x*2", "~off()");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());

        now(":b", "B+", "[1] x", "~[1] x", "~off()");
        assertEquals(List.of(FEWER + "p.Base$Cases ran '[1] x' 2 times in :a and :b together, and 3 times in the "
                + "baseline."), problems());
        assertEquals(List.of(new SharedResults.Skip(NESTED, "[1] x",
                "p.Base$Cases skipped '[1] x' 1 times in :a and :b together", "and 0 times in the baseline.")),
                check().skips());
    }

    @Test
    void removedClassIsTakenToHaveRunLeastAndSkippedMost() {
        before(":test", "A+ B+", "m()", "~m()");
        expect(":test", "A");
        now(":test", "A+", "m()");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());

        // Whether the class that is left skipped the test before, no report says.
        now(":test", "A+", "~m()");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'm()' 0 times in :test, and has to run 1 times."
                + unequal("m()", 1, 1)), problems());
        assertEquals(List.of(new SharedResults.Skip(NESTED, "m()", "p.Base$Cases skipped 'm()' 1 times in :test",
                "and the baseline explains 0 of them." + unequal("m()", 1, 1))), check().skips());
    }

    @Test
    void newClassIsTakenToRunWhatNotEveryClassRan() {
        before(":test", "A+ B+", "m()", "~m()");
        expect(":test", "A B C");
        now(":test", "A+ B+ C+", "m()*2", "~m()");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());

        now(":test", "A+ B+ C+", "m()", "~m()*2");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'm()' 1 times in :test, and has to run 2 times."
                + unequal("m()", 1, 1)), problems());
        assertEquals(List.of(new SharedResults.Skip(NESTED, "m()", "p.Base$Cases skipped 'm()' 2 times in :test",
                "and the baseline explains 1 of them." + unequal("m()", 1, 1))), check().skips());
    }

    /** Each class has its own invocation of a parameterized test. Which one the removed class had, no report says. */
    @Test
    void invocationOfARemovedClassCannotBeToldFromAMissingOne() {
        before(":test", "A+ B+", "[1] a", "[1] b");
        expect(":test", "A");
        now(":test", "A+", "[1] a");
        assertEquals(List.of(FEWER + "p.Base$Cases ran '[1] b' 0 times in :test, and has to run 1 times."
                + unequal("[1] b", 1, 0)), problems());
        now(":test", "A+", "[1] a", "[1] b");
        assertEquals(List.of(), problems());
    }

    @Test
    void newClassOwesNothingOfAnInvocationThatNotEveryClassHas() {
        before(":test", "A+ B+", "[1] a", "[1] b");
        expect(":test", "A B C");
        now(":test", "A+ B+ C+", "[1] a", "[1] b", "[1] c");
        assertEquals(List.of(), problems());
        now(":test", "A+ B+ C+", "[1] a", "[1] c");
        assertEquals(List.of(FEWER + "p.Base$Cases ran '[1] b' 0 times in :test, and has to run 1 times."
                + unequal("[1] b", 1, 0)), problems());
    }

    /** The renamed class is one that is gone and a new one, so its skip or its run is taken for a new one. */
    @Test
    void renamedClassFailsIfNotEveryClassRanATest() {
        before(":test", "A+ B+", "m()", "~m()");
        expect(":test", "A R");
        now(":test", "A+ R+", "m()", "~m()");
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'm()' 1 times in :test, and has to run 2 times."
                + unequal("m()", 1, 1)), problems());
        assertEquals(List.of(new SharedResults.Skip(NESTED, "m()", "p.Base$Cases skipped 'm()' 1 times in :test",
                "and the baseline explains 0 of them." + unequal("m()", 1, 1))), check().skips());
    }

    @Test
    void editOfTheNestedClassExcusesAMissingTestAndNotAMissingRun() {
        before(":test", "A B", "inherited()*2", "second()*2");
        expect(":test", "A B");
        edited.addAll(List.of("p.Base", "p.ATest", "p.BTest"));
        now(":test", "A B", "inherited()*2");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals("p.Base$Cases ran 'second()' 0 times in :test, and 2 times in the baseline", all.lost());

        now(":test", "A B", "inherited()");
        assertEquals(List.of(notExecuted("p.ATest", "are those of 1 runs", "p.ATest, p.BTest"),
                notExecuted("p.BTest", "are those of 1 runs", "p.ATest, p.BTest")), problems());
    }

    @Test
    void classWithoutAResultOfItsOwnNeedsARunOfTheNestedClass() {
        before(":test", "A+ B", "inherited()*2");
        expect(":test", "A B C");
        now(":test", "A+ B C", "inherited()*3");
        assertEquals(List.of(), problems());
        now(":test", "A+ B C", "inherited()*2");
        String due = "p.ATest, p.BTest, p.CTest";
        assertEquals(List.of(FEWER + "p.Base$Cases ran 'inherited()' 2 times in :test, and 1 times for each test class "
                + "that ran it in the baseline. Due now: " + due + ".",
                notExecuted("p.BTest", "are those of 2 runs", due),
                notExecuted("p.CTest", "are those of 2 runs", due)), problems());
    }

    /** The baseline does not know the nested class. A method has one result for each run of its class. */
    @Test
    void methodsOfANewNestedClassShowItsRuns() {
        inventory.put(":test", new TreeMap<>());
        expect(":test", "A B");
        now(":test", "A B", "inherited()*2", "[1] x*4");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.notices());

        now(":test", "A B", "inherited()", "[1] x*4");
        assertEquals(List.of(notExecuted("p.ATest", "are those of 1 runs", "p.ATest, p.BTest"),
                notExecuted("p.BTest", "are those of 1 runs", "p.ATest, p.BTest")), problems());
    }

    @Test
    void invocationsWithoutAMethodNameShowRunsWithANotice() {
        expect(":test", "A B");
        now(":test", "A B", "[1] x*2", "[2] y");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of("p.ATest, p.BTest have no result of their own. They inherit p.Base$Cases, whose results "
                + "in :test are those of 2 runs if the most frequent name has one result for each run. The reports do "
                + "not name the methods of these tests, so a name that comes up several times in a run could stand in "
                + "for a run that is missing."), all.notices());

        now(":test", "A B", "[1] x", "[2] y");
        assertEquals(List.of(notExecuted("p.ATest", "are those of 1 runs", "p.ATest, p.BTest"),
                notExecuted("p.BTest", "are those of 1 runs", "p.ATest, p.BTest")), problems());
    }

    @Test
    void namesThatTheClassesDidNotRunEquallyOftenShowNoRun() {
        before(":test", "A B", "[1] x*3");
        expect(":test", "A B C");
        now(":test", "A B C", "[1] x*4");
        String evidence = "do not show how many runs they are of, because the test classes of the baseline did not "
                + "run its tests equally often";
        String due = "p.ATest, p.BTest, p.CTest";
        assertEquals(List.of(notExecuted("p.ATest", evidence, due), notExecuted("p.BTest", evidence, due),
                notExecuted("p.CTest", evidence, due)), problems());
    }

    @Test
    void skipOfAClassMovesWithIt() {
        before(":a", "A+ B+", "inherited()*2", "~off()*2");
        expect(":a", "A B");
        expect(":b", "B");
        edited.add("p.BTest");
        now(":a", "A+", "inherited()", "~off()");
        now(":b", "B+", "inherited()", "~off()");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(List.of(), all.skips());
    }

    @Test
    void ownResultsAreWhatIsLeftWithoutTheSharedNestedClass() {
        before(":test", "A+ B", "inherited()*2", "~off()*2");
        SortedMap<String, SortedMap<String, Integer>> methods = new TreeMap<>();
        methods.put("p.PlainTest", new TreeMap<>(Map.of("one()", 1)));
        methods.put("p.PlainTest$Inner", new TreeMap<>(Map.of("deep()", 1)));
        TestCounts plain = new TestCounts(2, 0, 0, methods, new TreeMap<>());
        inventory.get(":test").put("p.PlainTest", plain);
        graph.test(":test", "p/PlainTest");
        expect(":test", "A B");
        now(":test", "A+ B", "inherited()*2", "~off()*2");
        SharedResults all = check();

        SortedMap<String, TestCounts> own = all.own(inventory).get(":test");
        assertEquals(Set.of("p.ATest", "p.PlainTest"), own.keySet());
        assertEquals(counts("p.ATest"), own.get("p.ATest"));
        assertEquals(plain, own.get("p.PlainTest"));
        assertTrue(all.decides("p.ATest"));
        assertTrue(all.decides("p.BTest"));
        assertFalse(all.decides("p.PlainTest"));
    }

    @Test
    void nestedClassOfOneClassIsNotShared() {
        before(":test", "A+", "inherited()");
        expect(":test", "A");
        now(":test", "A+");
        SharedResults all = check();
        assertEquals(List.of(), all.problems());
        assertEquals(inventory, all.own(inventory));
        assertFalse(all.decides("p.ATest"));
    }
}
