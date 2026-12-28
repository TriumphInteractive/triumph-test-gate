package com.triumphinteractive.testgate.core.cli;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.set;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** What {@code explain} says about a page. {@link MainTest} covers classes. */
class ExplanationTest {

    private static final String PAGE = "grails-app/views/order/show.gsp";

    private final GraphFixture graph = new GraphFixture().production("p/OrderController", "show()V=1")
            .test(":test", "p/PageTest", "p/OrderController").test(":test", "p/ModelTest", "p/OrderController")
            .test(":test", "p/NameTest").put("gsp_order_show", null, false, "run()V=1")
            .edge("class:p/OrderController", "file:" + PAGE, "renders")
            .edge("class:p/NameTest", "file:" + PAGE, "renders")
            .edge("class:gsp_order_show", "file:" + PAGE, EdgeKinds.GSP_CLASS)
            .edge("file:" + PAGE, "class:gsp_order_show", EdgeKinds.GSP_CLASS);
    private final SortedMap<String, SortedSet<String>> boot = new TreeMap<>();
    private final SortedMap<String, SortedSet<String>> coverage = new TreeMap<>(Map.of(
            "p.PageTest", set("p/PageTest", "p/OrderController", "gsp_order_show"),
            "p.ModelTest", set("p/ModelTest", "p/OrderController"), "p.NameTest", set("p/NameTest")));

    private final SortedSet<String> compilingTests = new TreeSet<>();

    private List<String> explain(String test) {
        return explain(PAGE, test);
    }

    private List<String> explain(String file, String test) {
        SortedMap<String, TestCounts> counts = new TreeMap<>();
        for (String name : coverage.keySet()) {
            counts.put(name, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>()));
        }
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), boot, set(), coverage, set(),
                compilingTests, new TreeMap<>(Map.of(":test", counts)), new TreeMap<>(), new TreeMap<>(),
                new TreeMap<>(Map.of(":test", boot)));
        List<String> lines = new ArrayList<>();
        new Explanation(graph.data(null), new BaselineFiles.Loaded(baseline, graph.data("b"), "", "", true, List.of()))
                .print(file, test, lines::add);
        return lines;
    }

    @Test
    void pageNamesTheTestsThatRenderedIt() {
        graph.files.add(PAGE);
        String path = "file:" + PAGE + " -> class:p/OrderController -> test:p.ModelTest";
        assertEquals(List.of(PAGE + " can affect 3 test classes", "  " + path,
                "  file:" + PAGE + " -> class:p/NameTest -> test:p.NameTest",
                "  file:" + PAGE + " -> class:gsp_order_show -> test:p.PageTest",
                "A change of the page that leaves its references alone selects 2 of them (with policy.bodyChanges = "
                        + "'recorded'):",
                "  p.NameTest refers to the file itself.", "  p.PageTest ran gsp_order_show in the recording."),
                explain(null));
        assertEquals(List.of(path, "p.ModelTest did not render " + PAGE + " in the recording and does not refer to it "
                + "itself. So a change of the page that leaves its references alone does not select it by this path "
                + "(with policy.bodyChanges = 'recorded')."), explain("p.ModelTest"));
        assertEquals(1, explain("p.NameTest").size());
        // Pages that ran at boot follow other rules.
        boot.put("gsp_order_show", set("run()V"));
        assertEquals(List.of(path), explain("p.ModelTest"));
        assertEquals(4, explain(null).size());
    }

    /** Else the answer would be that no change of the file selects the test. */
    @Test
    void aTestThatRunsEachTimeIsNamed() {
        graph.files.add(PAGE);
        compilingTests.add("p.ModelTest");
        List<String> lines = explain("p.ModelTest");
        assertEquals("p.ModelTest compiled another version of a class of the project in the recording, or ran one. "
                + "What that version depends on is not known, so the test runs each time.", lines.getFirst());
        assertEquals(3, lines.size());
        assertEquals(lines.getFirst(), explain(null, "p.ModelTest").getFirst());
        assertEquals(1, explain("p.NameTest").size());
    }

    @Test
    void pageNamesTheTestsThatRanAClassWhichCanReadIt() {
        graph.files.add(PAGE);
        graph.production("p/PageText").test(":test", "p/TextTest", "p/PageText")
                .edge("class:p/PageText", "file:" + PAGE, EdgeKinds.READS);
        coverage.put("p.TextTest", set("p/TextTest", "p/PageText"));
        List<String> lines = explain(null);
        assertEquals(List.of("A change of the page that leaves its references alone selects 3 of them (with "
                + "policy.bodyChanges = 'recorded'):", "  p.NameTest refers to the file itself.",
                "  p.PageTest ran gsp_order_show in the recording.",
                "  p.TextTest ran p.PageText in the recording, which can read the file as text."),
                lines.subList(5, lines.size()));
        assertEquals(1, explain("p.TextTest").size());
        assertEquals(2, explain("p.ModelTest").size());
    }

    /** ModelTest ran the controller, which uses the class. NameTest ran only Outer, which uses the controller. */
    @Test
    void classNamesTheTestsThatAChangeOfItsShapeSelects() {
        String file = "src/main/java/p/Rules.java";
        graph.production("p/Rules", "run()V=1").production("p/Outer", "run()V=1").uses("p/OrderController", "p/Rules")
                .uses("p/Outer", "p/OrderController");
        coverage.put("p.NameTest", set("p/NameTest", "p/Outer"));
        String limit = "Unless a rule asks for all tests of a task, ";
        assertEquals(List.of(limit + "any change selects at most 2 of them (with policy.bodyChanges = "
                + "'recorded'):",
                "  p.ModelTest: It ran p.OrderController in the recording, which depends on p.Rules, and p.Rules changed.",
                "  p.PageTest: It ran p.OrderController in the recording, which depends on p.Rules, and p.Rules changed."),
                explain(file, null).subList(4, 7));
        assertEquals(7, explain(file, null).size());
        assertEquals(List.of("class:p/Rules -> class:p/OrderController -> class:p/Outer -> test:p.NameTest",
                "p.NameTest ran nothing in the recording that depends on " + file + ". So unless a rule asks for all "
                        + "tests of its task, no change of it selects it by this path (with policy.bodyChanges = 'recorded')."),
                explain(file, "p.NameTest"));
        assertEquals(1, explain(file, "p.ModelTest").size());
    }
}
