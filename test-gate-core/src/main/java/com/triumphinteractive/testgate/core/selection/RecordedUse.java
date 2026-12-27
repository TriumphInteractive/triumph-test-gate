package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * What the recording says about tests and classes. A class counts together with its nested classes, closures, and trait
 * helpers, and is named by its top-level class with dots.
 *
 * <p>If only method bodies of a class changed, a test that did not run the class does the same as in the recording: it
 * never gets to changed code. That does not hold for a test that depends on state which another test left in the JVM,
 * and the recording says nothing about code in another process that a test starts, see {@link #gap}.
 *
 * <p>The same holds for the text of a Groovy server page. Grails keeps the class of a page and never what it wrote:
 * each time it renders a page, a template, or a layout, it runs the class again, so each test has it in its recording.
 */
public final class RecordedUse {

    private final CoverageBaseline coverage;
    private final List<DependencyGraph> graphs;
    private final Map<String, Set<String>> ran = new HashMap<>();
    private final Set<String> seen = new HashSet<>();
    private final Map<String, Set<String>> references = new HashMap<>();
    private final Map<String, Set<String>> referencesOfTests = new HashMap<>();
    private final Set<String> usedByOthers = new HashSet<>();
    private final Set<String> startProcesses = new HashSet<>();
    /** For each graph, the top-level page classes of each file node. */
    private final List<Map<String, Set<String>>> pages = new ArrayList<>();
    private final PageReaders pageReaders;
    private final Set<String> tests = new HashSet<>();

    public RecordedUse(CoverageBaseline coverage, List<DependencyGraph> graphs) {
        this.coverage = coverage;
        this.graphs = graphs;
        this.pageReaders = new PageReaders(graphs);
        coverage.testCoverage().forEach((test, classes) -> {
            Set<String> names = new HashSet<>();
            classes.forEach(name -> names.add(ImpactGraph.topLevel(name)));
            ran.put(test, names);
            seen.addAll(names);
        });
        coverage.bootMethods().keySet().forEach(name -> seen.add(ImpactGraph.topLevel(name)));
        for (DependencyGraph graph : graphs) {
            Map<String, Set<String>> pagesOfFiles = new HashMap<>();
            pages.add(pagesOfFiles);
            graph.tests().values().forEach(tests::addAll);
            for (Edge edge : graph.edges()) {
                pageReaders.add(edge);
                if (!edge.source().startsWith(NodeIds.CLASS)) {
                    continue;
                }
                String source = edge.source().substring(NodeIds.CLASS.length());
                if (edge.target().startsWith(NodeIds.CLASS)) {
                    String target = edge.target().substring(NodeIds.CLASS.length());
                    String type = ImpactGraph.topLevel(target);
                    references.computeIfAbsent(source, key -> new HashSet<>()).add(type);
                    if (!type.equals(ImpactGraph.topLevel(source))) {
                        usedByOthers.add(target);
                    }
                } else if (edge.kind().equals(EdgeKinds.STARTS)) {
                    startProcesses.add(source);
                } else if (edge.kind().equals(EdgeKinds.GSP_CLASS)) {
                    pagesOfFiles.computeIfAbsent(edge.target(), key -> new HashSet<>())
                            .add(ImpactGraph.topLevel(source));
                } else if (edge.target().startsWith(NodeIds.FILE) && !edge.kind().equals(EdgeKinds.MAY_RENDER)) {
                    references.computeIfAbsent(source, key -> new HashSet<>()).add(edge.target());
                }
            }
        }
    }

    /**
     * The page class of a file if the recording can decide about a change of its text: the file is one analyzable page
     * in every graph, a test rendered it, it did not run while a shared context booted, and the recording can also show
     * who read it as text, see {@link #readerThatRan}: each class that may do so is a test or left a trace, and none of
     * them, or of the classes that use them, ran while a shared context booted.
     *
     * @return the name of the class, or {@code null}
     */
    public String pageOf(String fileNode) {
        Set<String> classes = new HashSet<>();
        for (int i = 0; i < graphs.size(); i++) {
            Set<String> ofFile = pages.get(i).get(fileNode);
            if (ofFile == null
                    || graphs.get(i).unanalyzableFiles().containsKey(fileNode.substring(NodeIds.FILE.length()))) {
                return null;
            }
            classes.addAll(ofFile);
        }
        if (classes.size() != 1
                || !pageReaders.of(fileNode).stream().allMatch(type -> tests.contains(type) || seen.contains(type))
                || pageReaders.usersOf(fileNode).stream().anyMatch(type -> BootRules.ranAtBoot(coverage, type))) {
            return null;
        }
        String page = classes.iterator().next();
        return !BootRules.pageRanAtBoot(coverage, page) && ran.values().stream().anyMatch(units -> units.contains(page))
                ? page : null;
    }

    /**
     * A class that the test ran and that may read the file as text, itself or with a path that it gets from a class
     * that it refers to or inherits from.
     *
     * @return the name of the top-level class, or {@code null}
     */
    public String readerThatRan(String test, String fileNode) {
        return pageReaders.usersOf(fileNode).stream().filter(type -> ran(test, type)).findFirst().orElse(null);
    }

    /** Whether the page refers to the same pages, layouts, tag libraries, and controllers in every graph. */
    boolean sameReferences(String fileNode) {
        return graphs.stream().map(graph -> {
            SortedSet<Edge> result = new TreeSet<>();
            for (Edge edge : graph.edges().tailSet(new Edge(fileNode, "", ""))) {
                if (!edge.source().equals(fileNode)) {
                    break;
                }
                if (!edge.kind().equals(EdgeKinds.GSP_CLASS)) {
                    result.add(edge);
                }
            }
            return result;
        }).distinct().count() == 1;
    }

    /** Whether any test or the start of a shared context ran the class. If not, the recorder may have missed it. */
    public boolean seen(String type) {
        return seen.contains(type);
    }

    /** Whether a class outside of the top-level class refers to this one, given by its internal name. */
    boolean usedByOthers(String name) {
        return usedByOthers.contains(name);
    }

    /**
     * Why the recording may not show everything that the test class runs, as the beginning of a sentence, or
     * {@code null}. Only what the test ran and its own classes count: in a large application nearly every class is
     * connected with one that can start a process.
     */
    public String gap(String test) {
        if (!complete(test)) {
            return "The recording does not show what all of its tests run";
        }
        if (startProcesses.isEmpty()) {
            return null;
        }
        Set<String> classes = new TreeSet<>(coverage.testCoverage().get(test));
        for (DependencyGraph graph : graphs) {
            classes.addAll(TestFamily.members(test, graph).keySet());
        }
        return classes.stream().filter(startProcesses::contains).findFirst()
                .map(name -> "It uses " + BootRules.dotted(name) + ", which can start another process, and the "
                        + "recording does not show what runs there").orElse(null);
    }

    /** Whether the recording ran every test of the class, in each task that has it. */
    private boolean complete(String test) {
        List<TestCounts> results = coverage.inventory().values().stream().map(tests -> tests.get(test))
                .filter(Objects::nonNull).toList();
        return ran.containsKey(test) && !results.isEmpty()
                && results.stream().allMatch(counts -> counts.skipped() == 0);
    }

    public boolean ran(String test, String type) {
        return ran.getOrDefault(test, Set.of()).contains(type);
    }

    /**
     * Whether the test class, one of its nested classes, or a base class of these refers to the class directly. Such a
     * test can read a field, which leaves no trace in the recording.
     *
     * @param type name of a top-level class, or a file node
     */
    public boolean refers(String test, String type) {
        return referencesOfTests.computeIfAbsent(test, key -> {
            Set<String> names = new HashSet<>();
            for (DependencyGraph graph : graphs) {
                TestFamily.members(test, graph).keySet()
                        .forEach(member -> names.addAll(references.getOrDefault(member, Set.of())));
            }
            return names;
        }).contains(type);
    }
}
