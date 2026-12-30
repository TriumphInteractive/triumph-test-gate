package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.Reason;
import com.triumphinteractive.testgate.core.selection.Selection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SummaryTest {

    private static SortedMap<String, SortedSet<String>> tests(Map<String, List<String>> tests) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        tests.forEach((task, names) -> result.put(task, new TreeSet<>(names)));
        return result;
    }

    private static Selection selection(Decision decision, Map<String, List<String>> selected,
            Map<String, List<String>> wouldSelect) {
        return new Selection(decision, Decision.SCOPED, "b", "h", true, List.of(), decision == Decision.SCOPED ? List.of()
                : List.of(new Reason("SHADOW_MODE", "", "Shadow.", List.of())), tests(selected), tests(wouldSelect),
                new TreeMap<>(), new TreeMap<>(), List.of());
    }

    @Test
    void planNamesTheTasksAndAFewTests() {
        Path plan = Path.of("selection.json");
        Map<String, List<String>> chosen = Map.of(":it", List.of(), ":test", List.of("p.A", "p.B"));
        SortedMap<String, SortedSet<String>> known = tests(Map.of(":it", List.of("p.W"), ":test",
                List.of("p.A", "p.B", "p.C"), ":none", List.of()));
        List<String> lines = new ArrayList<>();
        Summary.print(selection(Decision.SCOPED, chosen, chosen), known, path -> false, plan, lines::add);
        assertEquals(List.of("SCOPED: 2 of 4 test classes (50.0%)", "  :it 0 of 1, :test 2 of 3", "  p.A", "  p.B",
                "  Why each was chosen: testReasons in selection.json"), lines);

        List<String> many = IntStream.range(10, 21).mapToObj(i -> "p.T" + i).toList();
        lines.clear();
        Summary.print(selection(Decision.FULL, Map.of(":test", many), Map.of(":test", many)),
                tests(Map.of(":test", many)), path -> false, plan, lines::add);
        assertEquals(List.of("FULL: SHADOW_MODE: Shadow.", "  The selector alone would have chosen 11 of 11 test classes "
                + "(100.0%)", "  Why each was chosen: testReasons in selection.json"), lines);
    }

    @Test
    void changesThatAreLeftOutSayWhy() {
        Map<String, List<String>> none = Map.of(":test", List.of());
        Selection selection = new Selection(Decision.SCOPED, Decision.SCOPED, "b", "h", true, List.of(), List.of(),
                tests(none), tests(none), new TreeMap<>(), new TreeMap<>(),
                List.of("design/a.svg", "other/A.java", "other/B.java"));
        List<String> lines = new ArrayList<>();
        Summary.print(selection, tests(Map.of(":test", List.of("p.A"))), path -> path.startsWith("other/"),
                Path.of("selection.json"), lines::add);
        assertEquals(List.of("SCOPED: 0 of 1 test classes (0.0%)",
                "  2 changed files belong to no project that a gated test task uses: other/A.java, other/B.java",
                "  policy.ignored leaves out 1 changed file: design/a.svg"), lines);
    }

    /** Two tasks share a directory of classes, and :it leaves out what :test runs. */
    @Test
    void classThatATaskNeverRanDoesNotCount() {
        GraphFixture graph = new GraphFixture().test(":test", "p/A").test(":it", "p/A").test(":it", "p/W");
        TestCounts passed = new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>());
        SortedMap<String, SortedMap<String, TestCounts>> inventory = new TreeMap<>(Map.of(":test",
                new TreeMap<>(Map.of("p.A", passed, "p.Deleted", passed)), ":it", new TreeMap<>(Map.of("p.W", passed))));
        CoverageBaseline coverage = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(), new TreeSet<>(), inventory, new TreeMap<>());
        Map<String, List<String>> none = Map.of(":it", List.of(), ":test", List.of());
        assertEquals(tests(Map.of(":it", List.of("p.W"), ":test", List.of("p.A"))),
                Summary.known(selection(Decision.SCOPED, none, none), graph.data(null), coverage));
        // A new test counts from its first plan on.
        Map<String, List<String>> added = Map.of(":it", List.of("p.New"), ":test", List.of());
        assertEquals(tests(Map.of(":it", List.of("p.New", "p.W"), ":test", List.of("p.A"))),
                Summary.known(selection(Decision.SCOPED, added, added), graph.data(null), coverage));
    }

    /** All tests of :it run, and its filter leaves out most of its classes. The plan has to keep them. */
    @Test
    void classesThatMayHaveNoTestAreNamedButNotCounted() {
        SortedMap<String, SortedSet<String>> all = tests(Map.of(":it", List.of("p.W", "p.X", "p.Y"), ":test",
                List.of("p.A", "p.B", "p.C")));
        SortedMap<String, SortedSet<String>> chosen = tests(Map.of(":it", List.of("p.W", "p.X", "p.Y"), ":test",
                List.of()));
        Selection selection = new Selection(Decision.FULL, Decision.SCOPED, "b", "h", true, List.of(),
                List.of(new Reason("SHADOW_MODE", "", "Shadow.", List.of())), all, chosen, new TreeMap<>(),
                tests(Map.of(":it", List.of("p.X", "p.Y"))), List.of());
        List<String> lines = new ArrayList<>();
        Summary.print(selection, all, path -> false, Path.of("selection.json"), lines::add);
        assertEquals(List.of("FULL: SHADOW_MODE: Shadow.",
                "  The selector alone would have chosen 1 of 4 test classes (25.0%)", "  :it 1 of 1, :test 0 of 3",
                "  Not counted: 2 chosen classes of which no test ran in the recording, for example because a filter "
                        + "leaves them out", "  p.W", "  Why each was chosen: testReasons in selection.json"), lines);
        assertEquals("Shadow check: the selector alone would have run 1 of 4 test classes (25.0%). It would have "
                + "missed nothing: the 1 test class that failed is among them.",
                Summary.shadow(selection, tests(Map.of(":it", List.of("p.W")))));
    }

    @Test
    void shadowCheckSaysWhatWouldHaveBeenMissed() {
        Selection selection = selection(Decision.FULL, Map.of(":it", List.of("p.A"), ":test", List.of("p.A", "p.B", "p.C")),
                Map.of(":it", List.of(), ":test", List.of("p.A", "p.B")));
        String start = "Shadow check: the selector alone would have run 2 of 4 test classes (50.0%). ";
        assertEquals(start + "No test failed, so it would have missed nothing.", Summary.shadow(selection, tests(Map.of())));
        assertEquals(start + "It would have missed nothing: the 1 test class that failed is among them.",
                Summary.shadow(selection, tests(Map.of(":test", List.of("p.A")))));
        assertEquals(start + "It would have missed nothing: the 2 test classes that failed are among them.",
                Summary.shadow(selection, tests(Map.of(":test", List.of("p.A", "p.B")))));
        // The same class in a task for which it was not chosen.
        assertEquals(start + "It would have MISSED 1 of the 2 test classes that failed.",
                Summary.shadow(selection, tests(Map.of(":it", List.of("p.A"), ":test", List.of("p.A")))));
    }

    @Test
    void shadowCheckOfAChangeThatNeedsAFullRunSaysSo() {
        SortedMap<String, SortedSet<String>> all = tests(Map.of(":test", List.of("p.A", "p.B")));
        Selection selection = new Selection(Decision.FULL, Decision.FULL, "b", "h", true, List.of(),
                List.of(new Reason("POLICY_PATH", "", "Rule.", List.of())), all,
                tests(Map.of(":test", List.of("p.A"))), new TreeMap<>(), new TreeMap<>(), List.of());
        assertEquals("Shadow check: this change runs everything without shadow mode too, so nothing would "
                + "have been missed.", Summary.shadow(selection, tests(Map.of(":test", List.of("p.B")))));
    }

    @Test
    void shareIsRoundedToTheNearestTenth() {
        assertEquals("1 of 3 test classes (33.3%)", Summary.share(1, 3));
        assertEquals("2 of 3 test classes (66.7%)", Summary.share(2, 3));
        assertEquals("1 of 8 test classes (12.5%)", Summary.share(1, 8));
        assertEquals("1 of 16 test classes (6.3%)", Summary.share(1, 16));
        assertEquals("0 of 0 test classes (0.0%)", Summary.share(0, 0));
    }

    @Test
    void somethingNeverLooksLikeNothingNorLessThanAllLikeAll() {
        assertEquals("1 of 3000 test classes (0.1%)", Summary.share(1, 3000));
        assertEquals("2999 of 3000 test classes (99.9%)", Summary.share(2999, 3000));
        assertEquals("0 of 3000 test classes (0.0%)", Summary.share(0, 3000));
        assertEquals("3000 of 3000 test classes (100.0%)", Summary.share(3000, 3000));
    }

    @Test
    void oneIsSingular() {
        assertEquals("1 of 1 test class (100.0%)", Summary.share(1, 1));
        assertEquals("0 of 1 test class (0.0%)", Summary.share(0, 1));
        assertEquals("1 test class", Summary.number(1, "test class"));
        assertEquals("0 test classes", Summary.number(0, "test class"));
        assertEquals("2 files", Summary.number(2, "file"));
        assertEquals("1 edge", Summary.number(1, "edge"));
    }

    private static Reason reason(String code, String subject, String message) {
        return new Reason(code, subject, message, List.of());
    }

    private static Reason view(String name, String after) {
        return reason("BOOT_VIEW_CHANGED", "class:" + name, name.replace('/', '.') + " depends on it." + after);
    }

    @Test
    void ruleOfAFileSaysMoreThanThatNothingIsKnownAboutIt() {
        Reason rule = reason("POLICY_PATH", "file:a.yml", "a.yml matches.");
        Reason other = reason("UNMAPPED_FILE", "file:b.txt", ImpactSelector.NOTHING_KNOWN + "b.txt.");
        // These say something that no rule says.
        Reason attributes = reason("UNMAPPED_FILE", "file:.gitattributes", ".gitattributes changed. It decides.");
        Reason ruleForAttributes = reason("POLICY_PATH", "file:.gitattributes", ".gitattributes matches.");
        assertEquals(List.of("POLICY_PATH: a.yml matches.", "POLICY_PATH: .gitattributes matches.",
                "UNMAPPED_FILE: " + ImpactSelector.NOTHING_KNOWN + "b.txt.",
                "UNMAPPED_FILE: .gitattributes changed. It decides."),
                Summary.lines(List.of(rule, ruleForAttributes,
                        reason("UNMAPPED_FILE", "file:a.yml", ImpactSelector.NOTHING_KNOWN + "a.yml."), other,
                        attributes)));
    }

    @Test
    void closuresAndNestedClassesAreOneLineWithTheirClass() {
        assertEquals(List.of("BOOT_VIEW_CHANGED: p.BootStrap depends on it. The same holds for 2 closures or nested "
                + "classes of p.BootStrap.", "BOOT_VIEW_CHANGED: p.BootStrapper depends on it.",
                "BOOT_VIEW_CHANGED: gsp_x$_run_closure1 depends on it. The same holds for 1 other closure or nested "
                + "class of gsp_x."),
                Summary.lines(List.of(view("p/BootStrap", ""), view("p/BootStrap$_closure1", ""),
                        view("p/BootStrap$_closure1$_closure2", ""), view("p/BootStrapper", ""),
                        view("gsp_x$_run_closure1", ""), view("gsp_x$_run_closure2", ""))));
        // Another file with another remedy is no repetition, and neither is another code.
        assertEquals(List.of("BOOT_VIEW_CHANGED: p.A depends on it. Git reports x.",
                "BOOT_VIEW_CHANGED: p.A$B depends on it.", "BOOT_METHOD_CHANGED: p.A$B.run() changed.",
                "BOOT_METHOD_CHANGED: p.A$C.run() changed."),
                Summary.lines(List.of(view("p/A", " Git reports x."), view("p/A$B", ""),
                        reason("BOOT_METHOD_CHANGED", "class:p/A$B", "p.A$B.run() changed."),
                        reason("BOOT_METHOD_CHANGED", "class:p/A$C", "p.A$C.run() changed."))));
    }
}
