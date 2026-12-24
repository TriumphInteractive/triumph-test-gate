package com.triumphinteractive.testgate.spring.graph;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.GraphBuilder;
import com.triumphinteractive.testgate.core.selection.ChangedFile;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.Selection;
import com.triumphinteractive.testgate.core.selection.SelectionInput;
import com.triumphinteractive.testgate.core.selection.SelectionPolicy;
import com.triumphinteractive.testgate.core.selection.WorkingTree;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** From an edited template to the selected tests, with the real graph and selector. */
class TemplateSelectionTest {

    @TempDir
    Path root;

    @Test
    void aTemplateThatIsIncludedThroughAPartOfAParameterSelectsTheTestOfTheCaller() throws IOException {
        SampleProject project = new SampleProject(root)
                .java("app.Home", "@Controller class Home { @GetMapping(\"/\") String home() { return \"screen\"; } }")
                .java("app.Other", "@Controller class Other { @GetMapping(\"/other\") String other() {"
                        + " return \"parts/slot\"; } }")
                .testJava("app.HomeTest", "class HomeTest { @org.junit.jupiter.api.Test void check() {"
                        + " new Home().home(); } }")
                .template("screen.html", "<div th:replace=\"~{layout :: page('slot')}\"></div>")
                .template("layout.html", "<div th:fragment=\"page(name)\"><i th:replace=\"~{|parts/${name}|}\"></i></div>")
                .template("parts/slot.html", "content").analyze();
        DependencyGraph base = graph(project, "b");
        project.template("parts/slot.html", "broken");

        Selection selection = select(base, graph(project, null), SampleProject.path("parts/slot.html"));

        assertEquals(Decision.SCOPED, selection.decision());
        assertEquals(Map.of(":test", Set.of("app.HomeTest")), selection.selectedTests());
    }

    private DependencyGraph graph(SampleProject project, String commit) throws IOException {
        ProjectLayout dirs = project.layout();
        ProjectLayout layout = new ProjectLayout(root, root, dirs.mainClassDirs(),
                new TreeMap<>(Map.of(":test", List.of(root.resolve("build/test")))), dirs.mainSourceDirs(),
                dirs.testSourceDirs(), dirs.mainResourceDirs(), dirs.testResourceDirs(), dirs.adapters());
        return GraphBuilder.build(layout, commit, List.of(new SpringBootGraphContributor()));
    }

    /** The only recorded test called the controller {@code Home}. */
    private static Selection select(DependencyGraph base, DependencyGraph head, String changed) {
        TestCounts counts = new TestCounts(1, 0, 0, new TreeMap<>(Map.of("check()", 1)), new TreeMap<>());
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(), new TreeSet<>(),
                new TreeMap<>(Map.of("app.HomeTest", new TreeSet<>(Set.of("app/Home")))), new TreeSet<>(),
                new TreeMap<>(Map.of(":test", new TreeMap<>(Map.of("app.HomeTest", counts)))), new TreeMap<>());
        WorkingTree tree = new WorkingTree("b", true, List.of(new ChangedFile(changed, ChangedFile.Status.MODIFIED)),
                new TreeMap<>(Map.of(changed, "changed")));
        SelectionPolicy policy = new SelectionPolicy(List.of(), List.of(), true, new TreeSet<>(), new TreeMap<>(),
                path -> false);
        return ImpactSelector.select(new SelectionInput(baseline, base, head, List.of(), new TreeMap<>(), "b", tree,
                new TreeMap<>(), List.of("src/main/resources"), policy, null, false, false));
    }
}
