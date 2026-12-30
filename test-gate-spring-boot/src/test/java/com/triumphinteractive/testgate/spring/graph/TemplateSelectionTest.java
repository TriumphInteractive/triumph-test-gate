package com.triumphinteractive.testgate.spring.graph;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.GraphBuilder;
import com.triumphinteractive.testgate.core.selection.BodyChanges;
import com.triumphinteractive.testgate.core.selection.ChangedFile;
import com.triumphinteractive.testgate.core.selection.Decision;
import com.triumphinteractive.testgate.core.selection.ImpactSelector;
import com.triumphinteractive.testgate.core.selection.LibraryAnnotations;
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

    @ParameterizedTest
    @CsvSource(delimiter = '^', quoteCharacter = '\u0002', textBlock = """
            ..    ^ |parts/${name}/slot|            ^ slot
            a/../.. ^ |parts/${name}/slot|          ^ slot
            ../x  ^ 'parts/' + ${name}              ^ x
            ../x  ^ |parts/${name}|                 ^ x
            slot  ^ |parts&#47;${name}|             ^ parts/slot
            slot  ^ |parts&#x2F;${name}|            ^ parts/slot
            slot  ^ |parts&sol;${name}|             ^ parts/slot
            slot  ^ &verbar;parts/&dollar;&lcub;name&rcub;&vert; ^ parts/slot
            """)
    void aComputedIncludeSelectsTheTestOfTheCaller(String argument, String expression, String target)
            throws IOException {
        SampleProject project = new SampleProject(root)
                .java("app.Home", "@Controller class Home { @GetMapping(\"/\") String home() { return \"screen\"; } }")
                .java("app.Other", "@Controller class Other { @GetMapping(\"/other\") String other() {"
                        + " return \"" + target + "\"; } }")
                .testJava("app.HomeTest", "class HomeTest { @org.junit.jupiter.api.Test void check() {"
                        + " new Home().home(); } }")
                .template("screen.html", "<div th:replace=\"~{layout :: page('" + argument + "')}\"></div>")
                .template("layout.html", "<div th:fragment=\"page(name)\"><i th:replace=\"~{" + expression
                        + "}\"></i></div>")
                .template(target + ".html", "content").analyze();
        DependencyGraph base = graph(project, "b");
        project.template(target + ".html", "broken");

        Selection selection = select(base, graph(project, null), SampleProject.path(target + ".html"));

        assertEquals(Decision.SCOPED, selection.decision());
        assertEquals(Map.of(":test", Set.of("app.HomeTest")), selection.selectedTests());
    }

    /** The advice no longer names {@code problem.html}, which shares its layout with a page that is rendered at boot. */
    @Test
    void aControllerThatReturnsAnotherViewChangesNoViewOfTheBoot() throws IOException {
        DependencyGraph base = graph(shop("base", "problem"), "b");
        SampleProject changed = shop("head", "problems");
        DependencyGraph head = graph(changed, null);
        assertEquals(Set.of("src/main/resources/templates/layout.html", "src/main/resources/templates/problem.html"),
                head.unknownUsers().keySet());

        Selection advice = select(base, head, "src/main/java/app/Home.java", BOOT);
        assertEquals(Decision.SCOPED, advice.decision(), advice.escalations()::toString);
        assertEquals(Map.of(":test", Set.of("app.HomeTest")), advice.selectedTests());

        for (String template : List.of("layout.html", "shell.html")) {
            assertEquals(Decision.FULL, select(base, base, SampleProject.path(template), BOOT).decision(), template);
        }
        assertEquals(Decision.FULL, select(base, head, SampleProject.path("problem.html"), BOOT).decision());
        assertEquals(Decision.SCOPED, select(base, base, SampleProject.path("problem.html"), BOOT).decision());
    }

    /** The analysis does not follow the call to the helper. What the recorder saw decides. */
    @Test
    void aControllerWhoseStartupMethodRendersThroughAHelperMakesItsViewsBootViews() throws IOException {
        SampleProject project = new SampleProject(root)
                .java("org.thymeleaf.TemplateEngine",
                        "public class TemplateEngine { public String process(String name, Object context) { return name; } }")
                .java("app.Home", """
                        @Controller class Home {
                            private String shell;
                            void prepare() { print(); }
                            private void print() { shell = new org.thymeleaf.TemplateEngine().process("shell", null); }
                            @GetMapping("/") String home() { return "home"; }
                        }""")
                .testJava("app.HomeTest", "class HomeTest { @org.junit.jupiter.api.Test void check() {"
                        + " new Home().home(); } }")
                .template("shell.html", "").template("home.html", "").analyze();
        DependencyGraph graph = graph(project, "b");
        for (String template : List.of("shell.html", "home.html")) {
            String path = SampleProject.path(template);
            assertEquals(Decision.FULL, select(graph, graph, path,
                    Map.of("app/Home", Set.of("<init>()V", "prepare()V", "print()V"))).decision(), template);
            assertEquals(Decision.SCOPED,
                    select(graph, graph, path, Map.of("app/Home", Set.of("<init>()V"))).decision(), template);
        }
    }

    private SampleProject shop(String directory, String view) throws IOException {
        return new SampleProject(root.resolve(directory))
                .java("app.Home", "@Controller class Home { @GetMapping(\"/\") String home() { return \"" + view
                        + "\"; } }")
                .java("org.thymeleaf.TemplateEngine",
                        "public class TemplateEngine { public String process(String name, Object context) { return name; } }")
                .java("app.Warmer", "class Warmer { public void run() {"
                        + " new org.thymeleaf.TemplateEngine().process(\"shell\", null); } }")
                .testJava("app.HomeTest", "class HomeTest { @org.junit.jupiter.api.Test void check() {"
                        + " new Home().home(); } }")
                .template("problem.html", "<html th:replace=\"~{layout :: page}\"></html>")
                .template("shell.html", "<html th:replace=\"~{layout :: page}\"></html>")
                .template("layout.html", "<html th:fragment=\"page\"></html>").analyze();
    }

    private static final Map<String, Set<String>> BOOT = Map.of("app/Warmer", Set.of("<init>()V", "run()V"));

    private DependencyGraph graph(SampleProject project, String commit) throws IOException {
        ProjectLayout dirs = project.layout();
        ProjectLayout layout = new ProjectLayout(dirs.projectDir(), dirs.projectDir(), dirs.mainClassDirs(),
                new TreeMap<>(Map.of(":test", List.of(dirs.projectDir().resolve("build/test")))), dirs.mainSourceDirs(),
                dirs.testSourceDirs(), dirs.mainResourceDirs(), dirs.testResourceDirs(), dirs.adapters());
        return GraphBuilder.build(layout, commit, List.of(new SpringBootGraphContributor()));
    }

    private static Selection select(DependencyGraph base, DependencyGraph head, String changed) {
        return select(base, head, changed, Map.of());
    }

    /** The only recorded test called the controller {@code Home}. */
    private static Selection select(DependencyGraph base, DependencyGraph head, String changed,
                                    Map<String, Set<String>> boot) {
        TreeMap<String, SortedSet<String>> bootMethods = new TreeMap<>();
        boot.forEach((name, methods) -> bootMethods.put(name, new TreeSet<>(methods)));
        TestCounts counts = new TestCounts(1, 0, 0, new TreeMap<>(), new TreeMap<>());
        CoverageBaseline baseline = new CoverageBaseline("b", new TreeMap<>(), bootMethods, new TreeSet<>(),
                new TreeMap<>(Map.of("app.HomeTest", new TreeSet<>(Set.of("app/Home")))), new TreeSet<>(),
                new TreeMap<>(Map.of(":test", new TreeMap<>(Map.of("app.HomeTest", counts)))), new TreeMap<>());
        WorkingTree tree = new WorkingTree("b", true, List.of(new ChangedFile(changed, ChangedFile.Status.MODIFIED)),
                new TreeMap<>(Map.of(changed, "changed")));
        SelectionPolicy policy = new SelectionPolicy(List.of(), List.of(), true, BodyChanges.RECORDED,
                new TreeSet<>(), new TreeMap<>(), path -> false, path -> false, path -> false);
        return ImpactSelector.select(new SelectionInput(baseline, base, head, List.of(), new TreeMap<>(), "b", tree,
                new TreeMap<>(), true, policy, null, false, false, LibraryAnnotations.none()));
    }
}
