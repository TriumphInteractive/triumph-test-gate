package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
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
 *
 * <p>{@link RecordedWalk} uses the same for changes that this class cannot decide alone.
 */
public final class RecordedUse {

    private final CoverageBaseline coverage;
    private final List<DependencyGraph> graphs;
    private final Map<String, Set<String>> ran = new HashMap<>();
    private final Set<String> seen = new HashSet<>();
    /** Internal names of the classes, each for itself, that a test or the start of a shared context ran. */
    private final Set<String> traced = new HashSet<>();
    private Map<String, SortedSet<String>> testsOfUnits;
    private Map<String, SortedSet<String>> testsOfReferences;
    private final Map<String, Set<String>> references = new HashMap<>();
    private final Map<String, Set<String>> referencesOfTests = new HashMap<>();
    private final Set<String> usedByOthers = new HashSet<>();
    private final Set<String> startProcesses = new HashSet<>();
    private final Set<String> inspectTypes = new HashSet<>();
    private final Set<String> listNestedTypes = new HashSet<>();
    /** For each graph, the top-level page classes of each file node. */
    private final List<Map<String, Set<String>>> pages = new ArrayList<>();
    private final Set<String> pageClasses = new HashSet<>();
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
            traced.addAll(classes);
            seen.addAll(names);
        });
        coverage.bootMethods().keySet().forEach(name -> seen.add(ImpactGraph.topLevel(name)));
        traced.addAll(coverage.bootMethods().keySet());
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
                } else if (edge.kind().equals(EdgeKinds.INSPECTS)) {
                    (edge.target().equals(NodeIds.NESTED_TYPES) ? listNestedTypes : inspectTypes).add(source);
                } else if (edge.kind().equals(EdgeKinds.GSP_CLASS)) {
                    pageClasses.add(ImpactGraph.topLevel(source));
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
        return pageOf(fileNode, Set.of());
    }

    /** @param whole the test tasks that run completely: what ran at the start of their contexts is no question any more */
    String pageOf(String fileNode, Set<String> whole) {
        String page = renderedPage(fileNode);
        SortedMap<String, SortedSet<String>> boot = whole.isEmpty() ? coverage.bootMethods() : bootOutside(whole);
        if (page == null
                || !pageReaders.of(fileNode).stream().allMatch(type -> tests.contains(type) || seen.contains(type))
                || pageReaders.usersOf(fileNode).stream().anyMatch(type -> BootRules.ranAtBoot(boot, type))) {
            return null;
        }
        return BootRules.pageRanAtBoot(boot, page) ? null : page;
    }

    private SortedMap<String, SortedSet<String>> bootOutside(Set<String> whole) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        coverage.taskBoot().forEach((task, methods) -> {
            if (!whole.contains(task)) {
                methods.forEach((type, names) -> result.computeIfAbsent(type, key -> new TreeSet<>()).addAll(names));
            }
        });
        return result;
    }

    /**
     * The page class of a file that is one analyzable page in every graph, and that a test or the start of a shared
     * context rendered.
     *
     * @return the name of the class, or {@code null}
     */
    String renderedPage(String fileNode) {
        Set<String> classes = new HashSet<>();
        for (int i = 0; i < graphs.size(); i++) {
            Set<String> ofFile = pages.get(i).get(fileNode);
            if (ofFile == null
                    || graphs.get(i).unanalyzableFiles().containsKey(fileNode.substring(NodeIds.FILE.length()))) {
                return null;
            }
            classes.addAll(ofFile);
        }
        if (classes.size() != 1) {
            return null;
        }
        String page = classes.iterator().next();
        return !testsThatRan(page).isEmpty() || BootRules.pageRanAtBoot(coverage, page) ? page : null;
    }

    /** The classes that can hold the path of the file: those that may read it as text, and their subclasses. */
    Set<String> holdersOf(String fileNode) {
        return pageReaders.holdersOf(fileNode);
    }

    /**
     * Whether a test or the start of a shared context ran code of the class itself, given by its internal name. That
     * Grails read the static fields of a page is no rendering.
     */
    boolean hasTrace(String name) {
        String type = ImpactGraph.topLevel(name);
        return traced.contains(name) && (!pageClasses.contains(type) || !testsThatRan(type).isEmpty()
                || BootRules.pageRanAtBoot(coverage, type));
    }

    /** The test classes with a class of the unit in their recording. */
    SortedSet<String> testsThatRan(String type) {
        if (testsOfUnits == null) {
            testsOfUnits = byValue(ran);
        }
        return testsOfUnits.getOrDefault(type, Collections.emptySortedSet());
    }

    /** The recorded test classes for which {@link #refers} is true. */
    SortedSet<String> testsReferringTo(String type) {
        if (testsOfReferences == null) {
            Map<String, Set<String>> ofTests = new HashMap<>();
            ran.keySet().forEach(test -> ofTests.put(test, referencesOf(test)));
            testsOfReferences = byValue(ofTests);
        }
        return testsOfReferences.getOrDefault(type, Collections.emptySortedSet());
    }

    private static Map<String, SortedSet<String>> byValue(Map<String, Set<String>> map) {
        Map<String, SortedSet<String>> result = new HashMap<>();
        map.forEach((key, values) ->
                values.forEach(value -> result.computeIfAbsent(value, unused -> new TreeSet<>()).add(key)));
        return result;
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
        return firstOf(test, startProcesses)
                .map(name -> "It uses " + BootRules.dotted(name) + ", which can start another process, and the "
                        + "recording does not show what runs there").orElse(null);
    }

    /**
     * A class of the test itself, or one that it ran, that looks at the members of types by reflection. That runs
     * nothing of them, so the recording does not show which types the test depends on. It matters only if more than
     * bodies changed.
     *
     * @return the name of the class, or {@code null}
     */
    public String inspector(String test) {
        return firstOf(test, inspectTypes).map(BootRules::dotted).orElse(null);
    }

    /** Whether an {@link #inspector} can also find closures and anonymous classes that never ran. */
    public boolean listsNestedTypes(String test) {
        return firstOf(test, listNestedTypes).isPresent();
    }

    /** The first class with the property that the test ran or that belongs to it. */
    private Optional<String> firstOf(String test, Set<String> wanted) {
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        Set<String> classes = new TreeSet<>(coverage.testCoverage().getOrDefault(test, Collections.emptySortedSet()));
        for (DependencyGraph graph : graphs) {
            classes.addAll(TestFamily.members(test, graph).keySet());
        }
        return classes.stream().filter(wanted::contains).findFirst();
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
        return referencesOf(test).contains(type);
    }

    private Set<String> referencesOf(String test) {
        return referencesOfTests.computeIfAbsent(test, key -> {
            Set<String> names = new HashSet<>();
            for (DependencyGraph graph : graphs) {
                TestFamily.members(test, graph).keySet()
                        .forEach(member -> names.addAll(references.getOrDefault(member, Set.of())));
            }
            return names;
        });
    }
}
