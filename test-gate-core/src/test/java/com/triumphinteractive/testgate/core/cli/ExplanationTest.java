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

    private List<String> explain(String test) {
        SortedMap<String, TestCounts> counts = new TreeMap<>();
        for (String name : List.of("p.PageTest", "p.ModelTest", "p.NameTest")) {
            counts.put(name, new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>()));
        }
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), boot, set(), new TreeMap<>(Map.of(
                "p.PageTest", set("p/PageTest", "p/OrderController", "gsp_order_show"),
                "p.ModelTest", set("p/ModelTest", "p/OrderController"), "p.NameTest", set("p/NameTest"))), set(),
                new TreeMap<>(Map.of(":test", counts)), new TreeMap<>());
        List<String> lines = new ArrayList<>();
        new Explanation(graph.data(null), new BaselineFiles.Loaded(baseline, graph.data("b"), "", "", true, List.of()))
                .print(PAGE, test, lines::add);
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
}
