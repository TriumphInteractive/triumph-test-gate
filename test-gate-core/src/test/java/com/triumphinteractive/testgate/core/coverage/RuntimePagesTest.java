package com.triumphinteractive.testgate.core.coverage;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.classInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;

class RuntimePagesTest {

    private static final String VIEWS = "shop/grails-app/views/";

    /** The names are those that Grails 8.0.2 gives to a file on each system. */
    @ParameterizedTest
    @CsvSource({
        "C:\\work\\my-repo, C__work_my_repo_shop_grails_app_views_order__row_gsp",
        "/home/me/my-repo,   home_me_my_repo_shop_grails_app_views_order__row_gsp",
        "/,                  _shop_grails_app_views_order__row_gsp"})
    void namesOfEachOperatingSystemAreTranslated(String root, String recorded) {
        RuntimePages pages = new RuntimePages(graph(List.of(), "order/_row.gsp", "gsp_shop_order_row_gsp"), root);

        assertEquals("gsp_shop_order_row_gsp", pages.translate(recorded));
        assertEquals("gsp_shop_order_row_gsp$_run_closure1", pages.translate(recorded + "$_run_closure1"));
        assertEquals("gsp_shop_order_row_gsp", pages.translate(recorded + "$_run_closure9"));
    }

    @Test
    void theNameOfAFileIsMadeFromItsAbsolutePath() {
        String name = RuntimePages.className(Path.of("grails-app", "views", "order", "_row.gsp"));
        assertTrue(name.endsWith("_grails_app_views_order__row_gsp"), name);
        assertTrue(name.matches("\\w+"), name);
    }

    @Test
    void collidingFilesAreRejected() {
        RuntimePages compiled = new RuntimePages(graph(List.of(), "a-b.gsp", "gsp_1_gsp", "a_b.gsp", "gsp_2_gsp",
                "c.gsp", "gsp_3_gsp"), "/r");
        assertEquals("Page class r_shop_grails_app_views_a_b_gsp can belong to each of [" + VIEWS + "a-b.gsp, " + VIEWS
                + "a_b.gsp]", problem(compiled, "r_shop_grails_app_views_a_b_gsp"));
        assertEquals("gsp_3_gsp", compiled.translate("r_shop_grails_app_views_c_gsp"));

        RuntimePages declared = new RuntimePages(graph(List.of(VIEWS + "a_b.gsp"), "a-b.gsp", "gsp_1_gsp"), "/r");
        assertTrue(problem(declared, "r_shop_grails_app_views_a_b_gsp").contains("can belong to each of"));
    }

    @Test
    void unknownAndUncompiledFilesAreRejected() {
        RuntimePages pages = new RuntimePages(graph(List.of(VIEWS + "x.gsp")), "/r");
        assertEquals("Page class other_x_gsp belongs to no known .gsp file", problem(pages, "other_x_gsp$_run_closure1"));
        assertTrue(problem(pages, "r_shop_grails_app_views_x_gsp").contains("exactly one precompiled class"));
    }

    @Test
    void onlyPagesAreRecognized() {
        assertTrue(RuntimePages.isPage("home_x_gsp$_run_closure1$_closure2"));
        assertTrue(RuntimePages.isPage("gsp_script_1"));
        assertTrue(RuntimePages.isPage("test_1700000000000"));
        assertTrue(RuntimePages.isInlineTemplate("test_1700000000000$_run_closure1"));
        assertFalse(RuntimePages.isInlineTemplate("test_1700000000000_gsp"));
        assertFalse(RuntimePages.isPage("p/x_gsp"));
        assertFalse(RuntimePages.isPage("Script1"));
    }

    private static String problem(RuntimePages pages, String className) {
        return assertThrows(IllegalArgumentException.class, () -> pages.translate(className)).getMessage();
    }

    /** @param links view and its class, alternating; each class has one nested class */
    static DependencyGraph graph(List<String> declared, String... links) {
        TreeMap<String, ClassInfo> classes = new TreeMap<>();
        TreeSet<Edge> edges = new TreeSet<>();
        TreeSet<String> files = new TreeSet<>(declared);
        for (int i = 0; i < links.length; i += 2) {
            files.add(VIEWS + links[i]);
            for (String name : List.of(links[i + 1], links[i + 1] + "$_run_closure1")) {
                classes.put(name, classInfo(name, null, "", new TreeMap<>(), new TreeSet<>(), new TreeSet<>(), false,
                        false));
                edges.add(new Edge("class:" + name, "file:" + VIEWS + links[i], "gsp-class"));
                edges.add(new Edge("file:" + VIEWS + links[i], "class:" + name, "gsp-class"));
            }
        }
        return new DependencyGraph("0".repeat(40), "sources", classes, edges, new TreeMap<>(Map.of()),
                new TreeSet<>(), files, new TreeMap<>(), new TreeMap<>(), new TreeSet<>());
    }
}
