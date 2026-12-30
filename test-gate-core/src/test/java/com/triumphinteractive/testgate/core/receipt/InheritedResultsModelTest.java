package com.triumphinteractive.testgate.core.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionDocument;
import com.triumphinteractive.testgate.core.selection.WorkingTree;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * A model of test classes that inherit one test of a nested class from {@code p.Base}, over every combination of
 * what each class ran before and after a change. Each class has exactly the results that it ran, as the test owners
 * give them.
 *
 * <p>Two things are checked for each combination. The verdict is the one that the truth about each class asks for:
 * a class that lost a run, skips more, or ran nothing fails, and a run in which nothing was lost passes. And the
 * verdict is the same as for classes that declare the test themselves, so that a report names them: an inherited
 * nested class has no rule of its own.
 */
class InheritedResultsModelTest {

    private static final String BASE_SOURCE = "src/test/java/p/Base.java";

    /** What a class ran of the inherited test, and whether a test of its own ran, in one task. */
    private record Ran(String task, String test, boolean own, int executed, int skipped) {

        int total() {
            return executed + skipped;
        }
    }

    /** One change of a project and the run after it. */
    private static final class Scenario {
        private final List<Ran> before = new ArrayList<>();
        private final List<Ran> after = new ArrayList<>();
        private final SortedMap<String, SortedSet<String>> expected = new TreeMap<>();
        private final List<Reason> escalations = new ArrayList<>();

        void before(String task, String test, boolean own, int executed, int skipped) {
            if (own || executed + skipped > 0) {
                before.add(new Ran(task, test, own, executed, skipped));
            }
        }

        void after(String task, String test, boolean own, int executed, int skipped) {
            if (own || executed + skipped > 0) {
                after.add(new Ran(task, test, own, executed, skipped));
            }
        }

        /** The class is a test class of the task now, and the plan expects it there. */
        void expect(String task, String test) {
            expected.computeIfAbsent(task, key -> new TreeSet<>()).add(test);
        }

        /** The plan names an edit of the source that can take tests away. */
        void edited(String source) {
            escalations.add(new Reason("TEST_WEAKENED", "file:" + source, "", List.of()));
        }

        /**
         * @param nested whether the reports name the nested class of the base class for the inherited test, or the
         *               test class as for a test that it declares
         * @return the codes of the problems, sorted
         */
        List<String> verify(boolean nested) {
            GraphFixture graph = nested ? new GraphFixture().put("p/Base", BASE_SOURCE, true)
                    .put("p/Base$Cases", BASE_SOURCE, true, "inherited()V=1")
                    : new GraphFixture().put("p/Base", BASE_SOURCE, true, "inherited()V=1");
            expected.forEach((task, tests) -> tests.forEach(test -> graph.test(task, test.replace('.', '/'))
                    .put(test.replace('.', '/'), "src/test/java/" + test.replace('.', '/') + ".java", true, "own()V=1")
                    .supertypes(test.replace('.', '/'), "p/Base")));
            GraphFixture base = graph.copy();
            List<Reason> changes = new ArrayList<>(escalations);
            for (Ran ran : before) {
                String type = ran.test().replace('.', '/');
                if (!graph.classes.containsKey(type)) {
                    String source = "src/test/java/" + type + ".java";
                    base.put(type, source, true, "own()V=1").supertypes(type, "p/Base");
                    changes.add(new Reason("TEST_WEAKENED", "file:" + source, "deleted", List.of()));
                }
            }
            Selection selection = new Selection(Decision.FULL, Decision.FULL, "b", "h", false, List.of(), changes,
                    expected, expected, new TreeMap<>(), new TreeMap<>(), List.of());
            String sources = SourcesDigest.of(new TreeMap<>());
            SelectionDocument plan = new SelectionDocument(selection, RunVerifierTest.runnable(selection), "plan",
                    "authoritative", null, "g", "c", "bg", true, new TreeMap<>(), BodyChanges.RECORDED,
                    new TreeMap<>(Map.of("java", "21")), new TreeMap<>(), "app", sources,
                    new TreeMap<>(), "sha256");
            CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                    new TreeMap<>(), new TreeSet<>(), counts(before, nested), new TreeMap<>());
            SortedMap<String, String> markers = new TreeMap<>();
            expected.keySet().forEach(task -> markers.put(task, "plan"));
            RunVerifier.Result result = RunVerifier.verify(new RunInput(plan, "app", new WorkingTree("h", false,
                    List.of(), new TreeMap<>()), sources, new TreeMap<>(), "sha256", graph.data(null), "g",
                    base.data(null), baseline, "c", new TreeMap<>(Map.of("java", "21")), markers, counts(after, nested), new TreeSet<>(), false));
            return result.problems().stream().map(Reason::code).sorted().toList();
        }

        private static SortedMap<String, SortedMap<String, TestCounts>> counts(List<Ran> results, boolean nested) {
            SortedMap<String, SortedMap<String, TestCounts>> counts = new TreeMap<>();
            for (Ran ran : results) {
                SortedMap<String, SortedMap<String, Integer>> executed = new TreeMap<>();
                SortedMap<String, SortedMap<String, Integer>> skipped = new TreeMap<>();
                if (ran.own()) {
                    executed.computeIfAbsent(ran.test(), key -> new TreeMap<>()).put("own()", 1);
                }
                String reportedClass = nested ? "p.Base$Cases" : ran.test();
                if (ran.executed() > 0) {
                    executed.computeIfAbsent(reportedClass, key -> new TreeMap<>()).put("inherited()", ran.executed());
                }
                if (ran.skipped() > 0) {
                    skipped.computeIfAbsent(reportedClass, key -> new TreeMap<>()).put("inherited()", ran.skipped());
                }
                counts.computeIfAbsent(ran.task(), key -> new TreeMap<>()).put(ran.test(), new TestCounts(
                        ran.total() + (ran.own() ? 1 : 0), ran.skipped(), 0, executed, skipped));
            }
            return counts;
        }
    }

    /**
     * @param mustFail a class lost a run, skips more than before, or ran nothing at all
     * @param clean    nothing of that kind happened, and no class skips what it did not skip before
     */
    private static void check(Scenario scenario, boolean mustFail, boolean clean, String what) {
        List<String> problems = scenario.verify(true);
        assertEquals(scenario.verify(false), problems, () -> "Another verdict than for declared tests: " + what);
        if (mustFail) {
            assertTrue(!problems.isEmpty(), () -> "Wrong pass: " + what);
        }
        if (clean) {
            assertEquals(List.of(), problems, () -> "False failure: " + what);
        }
    }

    private static boolean lost(int[] before, int[] after) {
        return after[0] < before[0] || after[0] + after[1] < before[0] + before[1];
    }

    /** Executed and skipped results of the inherited test in one class: none, one, or two. */
    private static final int[][] STATES = {{1, 0}, {0, 1}, {0, 0}, {2, 0}, {1, 1}, {0, 2}};
    private static final int[] NONE = {0, 0};

    private static List<int[][]> combinations(int[][] states, int classes) {
        List<int[][]> result = new ArrayList<>();
        result.add(new int[0][]);
        for (int i = 0; i < classes; i++) {
            List<int[][]> longer = new ArrayList<>();
            for (int[][] start : result) {
                for (int[] state : states) {
                    int[][] next = Arrays.copyOf(start, start.length + 1);
                    next[start.length] = state;
                    longer.add(next);
                }
            }
            result = longer;
        }
        return result;
    }

    /**
     * Two classes of one task, with any results of the inherited test, as with a condition or with parameters that
     * depend on the class. Then both stay, one is deleted, a third one is added, one is renamed, or a new one takes the
     * place of both.
     */
    @Test
    void oneTaskWithAnyResultsOfEachClass() {
        int checked = 0;
        for (int[] firstBefore : STATES) {
            for (int[] secondBefore : STATES) {
                if (firstBefore[0] + firstBefore[1] + secondBefore[0] + secondBefore[1] == 0) {
                    continue;
                }
                for (List<String> now : List.of(List.of("A", "B"), List.of("A"), List.of("A", "B", "C"),
                        List.of("A", "C"), List.of("C"))) {
                    for (boolean own : new boolean[] {false, true}) {
                        for (int[][] after : combinations(STATES, now.size())) {
                            checked++;
                            Scenario scenario = new Scenario();
                            scenario.before(":test", "p.ATest", own, firstBefore[0], firstBefore[1]);
                            scenario.before(":test", "p.BTest", own, secondBefore[0], secondBefore[1]);
                            boolean mustFail = false;
                            boolean newSkip = false;
                            for (int i = 0; i < now.size(); i++) {
                                String test = "p." + now.get(i) + "Test";
                                int[] before = now.get(i).equals("A") ? firstBefore
                                        : now.get(i).equals("B") ? secondBefore : NONE;
                                scenario.expect(":test", test);
                                scenario.after(":test", test, own, after[i][0], after[i][1]);
                                // A skip of a test that the class did not have before takes nothing away from it.
                                boolean hadIt = before[0] + before[1] > 0;
                                boolean ranNothing = !own && after[i][0] + after[i][1] == 0;
                                mustFail |= lost(before, after[i]) || hadIt && after[i][1] > before[1] || ranNothing;
                                newSkip |= after[i][1] > before[1];
                            }
                            String what = "before " + Arrays.toString(firstBefore) + " "
                                    + Arrays.toString(secondBefore) + ", now " + now + " "
                                    + Arrays.deepToString(after) + ", own " + own;
                            check(scenario, mustFail, !mustFail && !newSkip, what);
                        }
                    }
                }
            }
        }
        assertEquals(35 * 2 * (36 + 6 + 216 + 36 + 6), checked);
    }

    /**
     * Two classes that ran the inherited test once in each of their tasks, and then run in any of the two tasks. An
     * edit of a class, of the base class, or of the build script explains that a class runs elsewhere. None of them
     * explains that it runs less often.
     */
    @Test
    void twoTasksAndClassesThatRunElsewhere() {
        int checked = 0;
        for (int firstBefore = 1; firstBefore <= 3; firstBefore++) {
            for (int secondBefore = 1; secondBefore <= 3; secondBefore++) {
                for (int firstNow = 0; firstNow <= 3; firstNow++) {
                    for (int secondNow = 0; secondNow <= 3; secondNow++) {
                        for (int flags = 0; flags < 32; flags++) {
                            checked++;
                            boolean firstOwn = (flags & 1) != 0;
                            boolean secondOwn = (flags & 2) != 0;
                            boolean firstEdited = (flags & 4) != 0;
                            boolean baseEdited = (flags & 8) != 0;
                            // The plan can expect a class in a task that never ran it, as with a split by tag.
                            boolean everywhere = (flags & 16) != 0;
                            Scenario scenario = new Scenario();
                            if (firstEdited) {
                                scenario.edited("src/test/java/p/ATest.java");
                            }
                            if (baseEdited) {
                                scenario.edited(BASE_SOURCE);
                            }
                            for (int task = 1; task <= 2; task++) {
                                String name = task == 1 ? ":test" : ":integrationTest";
                                boolean[] ranBefore = {(firstBefore & task) != 0, (secondBefore & task) != 0};
                                boolean[] ranNow = {(firstNow & task) != 0, (secondNow & task) != 0};
                                boolean[] own = {firstOwn, secondOwn};
                                for (int i = 0; i < 2; i++) {
                                    String test = i == 0 ? "p.ATest" : "p.BTest";
                                    scenario.before(name, test, own[i] && ranBefore[i], ranBefore[i] ? 1 : 0, 0);
                                    scenario.after(name, test, own[i] && ranNow[i], ranNow[i] ? 1 : 0, 0);
                                    if (ranBefore[i] || ranNow[i] || everywhere) {
                                        scenario.expect(name, test);
                                    }
                                }
                            }
                            boolean bad = Integer.bitCount(firstNow) < Integer.bitCount(firstBefore)
                                    || Integer.bitCount(secondNow) < Integer.bitCount(secondBefore);
                            String what = "before " + firstBefore + " " + secondBefore + ", now " + firstNow + " "
                                    + secondNow + ", flags " + flags;
                            check(scenario, bad, !bad, what);
                        }
                    }
                }
            }
        }
        assertEquals(3 * 3 * 4 * 4 * 32, checked);
    }

    /**
     * Three classes with a test of their own, each of which ran or skipped the inherited test, as with a condition
     * that depends on the class. Then classes are deleted, added, or renamed, and each class that is there runs the
     * test, skips it, or has no result of it.
     */
    @Test
    void threeClassesWithAConditionAndClassesThatComeAndGo() {
        int[][] ranOrSkipped = {{1, 0}, {0, 1}};
        int[][] now = {{1, 0}, {0, 1}, {0, 0}};
        int checked = 0;
        for (int[][] before : combinations(ranOrSkipped, 3)) {
            // How many of A, B, and C are left, and how many new classes there are.
            for (int[] change : new int[][] {{2, 0}, {1, 0}, {3, 1}, {2, 1}, {2, 2}, {1, 1}}) {
                for (int[][] after : combinations(now, change[0] + change[1])) {
                    checked++;
                    Scenario scenario = new Scenario();
                    boolean mustFail = false;
                    boolean newSkip = false;
                    for (int i = 0; i < 3; i++) {
                        String test = "p." + "ABC".charAt(i) + "Test";
                        scenario.before(":test", test, true, before[i][0], before[i][1]);
                        if (i < change[0]) {
                            scenario.expect(":test", test);
                            scenario.after(":test", test, true, after[i][0], after[i][1]);
                            mustFail |= lost(before[i], after[i]) || after[i][1] > before[i][1];
                        }
                    }
                    for (int i = 0; i < change[1]; i++) {
                        int[] ran = after[change[0] + i];
                        scenario.expect(":test", "p.New" + i + "Test");
                        scenario.after(":test", "p.New" + i + "Test", true, ran[0], ran[1]);
                        newSkip |= ran[1] > 0;
                    }
                    String what = "before " + Arrays.deepToString(before) + ", left " + change[0] + ", new "
                            + change[1] + ", now " + Arrays.deepToString(after);
                    check(scenario, mustFail, !mustFail && !newSkip, what);
                }
            }
        }
        assertEquals(8 * (9 + 3 + 81 + 27 + 81 + 9), checked);
    }
}
