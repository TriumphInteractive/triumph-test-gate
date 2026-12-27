package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.ReverseClosure;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Edges of base graph, head graph, and coverage as one graph. */
public final class ImpactGraph {

    private static final String COVERAGE = "coverage";
    private static final Set<String> JVM_SOURCES = Set.of("java", "groovy", "kt", "scala");

    private final SortedSet<Edge> edges = new TreeSet<>();
    private final ReverseClosure atBootOnly;
    private final ReverseClosure withOwners;

    /** @param coverage may be {@code null} */
    public ImpactGraph(List<DependencyGraph> graphs, CoverageBaseline coverage) {
        this(graphs, coverage, name -> false);
    }

    /**
     * @param neverAtBoot whether no shared context can have used an object of the class, given by its internal name. For
     *                    the walk to what ran at boot, such a class implements nothing
     */
    ImpactGraph(List<DependencyGraph> graphs, CoverageBaseline coverage, Predicate<String> neverAtBoot) {
        Set<String> tests = new TreeSet<>();
        Set<String> dispatch = new HashSet<>();
        for (DependencyGraph graph : graphs) {
            graph.tests().values().forEach(tests::addAll);
            for (Edge edge : graph.edges()) {
                if (edge.source().startsWith(NodeIds.DISPATCH)) {
                    dispatch.add(edge.source());
                }
            }
        }
        if (coverage != null) {
            coverage.inventory().values().forEach(classes -> tests.addAll(classes.keySet()));
            coverage.testCoverage().forEach((test, classes) -> classes.forEach(name ->
                    edges.add(new Edge(NodeIds.testNode(test), NodeIds.classNode(name), COVERAGE))));
        }
        Set<String> lastingPages = lastingPages(graphs);
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (edge.kind().equals(EdgeKinds.MAY_RENDER) && lastingPages.contains(edge.target())) {
                    continue;
                }
                // A caller in one graph may need an implementation that exists only in the other.
                if (edge.kind().equals(EdgeKinds.DISPATCH) && edge.target().startsWith(NodeIds.DISPATCH)
                        && !dispatch.contains(edge.target())) {
                    continue;
                }
                // Views do not depend on their controller, but the tests of the controller see the views. For this
                // walk, the controller depends on its views.
                edges.add(edge.kind().equals(EdgeKinds.ROUTE_OWNER)
                        ? new Edge(edge.target(), edge.source(), EdgeKinds.ROUTE_OWNER) : edge);
            }
            for (ClassInfo info : graph.classes().values()) {
                String test = topLevel(info.name());
                if (tests.contains(test)) {
                    edges.add(new Edge(NodeIds.testNode(test), NodeIds.classNode(info.name()), EdgeKinds.TEST));
                }
                if (info.sourceFile() != null && !isJvmSource(info.sourceFile())) {
                    edges.add(new Edge(NodeIds.classNode(info.name()), NodeIds.fileNode(info.sourceFile()),
                            EdgeKinds.SOURCE));
                }
            }
        }
        SortedSet<Edge> atBoot = new TreeSet<>();
        for (Edge edge : edges) {
            if (edge.kind().equals(EdgeKinds.ROUTE_OWNER)) {
                activeAtBoot(edge.source(), coverage).forEach(name ->
                        atBoot.add(new Edge(NodeIds.classNode(name), edge.target(), EdgeKinds.ROUTE_OWNER)));
            } else if (mayHaveRunAtBoot(edge, coverage) && !(edge.source().startsWith(NodeIds.DISPATCH)
                    && edge.target().startsWith(NodeIds.CLASS)
                    && neverAtBoot.test(edge.target().substring(NodeIds.CLASS.length())))) {
                atBoot.add(edge);
            }
        }
        atBootOnly = new ReverseClosure(List.of(atBoot), Set.of());
        withOwners = new ReverseClosure(List.of(edges), Set.of());
    }

    /** Files with a page class in every graph. One graph alone does not say which pages are new. */
    private static Set<String> lastingPages(List<DependencyGraph> graphs) {
        Set<String> result = new HashSet<>();
        for (int i = 0; i < graphs.size() && graphs.size() > 1; i++) {
            Set<String> pages = new HashSet<>();
            for (Edge edge : graphs.get(i).edges()) {
                if (edge.kind().equals(EdgeKinds.GSP_CLASS) && edge.target().startsWith(NodeIds.FILE)) {
                    pages.add(edge.target());
                }
            }
            if (i == 0) {
                result.addAll(pages);
            } else {
                result.retainAll(pages);
            }
        }
        return result;
    }

    /** An edge of a method, see {@link EdgeKinds#inMethod}, does nothing at boot if the recorder did not see it run. */
    private static boolean mayHaveRunAtBoot(Edge edge, CoverageBaseline coverage) {
        String method = EdgeKinds.method(edge.kind());
        if (method == null || coverage == null || !edge.source().startsWith(NodeIds.CLASS)) {
            return true;
        }
        SortedSet<String> ran = coverage.bootMethods().get(edge.source().substring(NodeIds.CLASS.length()));
        return ran != null && (ran.isEmpty() || ran.contains(CoverageBaseline.ALL_METHODS) || ran.contains(method));
    }

    /**
     * The controller and its nested classes, as far as they did more at boot than being created. Only then may the
     * controller have rendered its views, which it does not refer to itself.
     */
    private static List<String> activeAtBoot(String controllerNode, CoverageBaseline coverage) {
        if (coverage == null) {
            return List.of();
        }
        String controller = controllerNode.substring(NodeIds.CLASS.length());
        var boot = coverage.bootMethods();
        List<String> active = new ArrayList<>();
        if (boot.containsKey(controller) && BootRules.moreThanWiring(boot.get(controller))) {
            active.add(controller);
        }
        // '%' immediately follows '$' in the sorted map, so this range contains exactly the nested classes.
        boot.subMap(controller + "$", controller + "%").forEach((name, methods) -> {
            if (BootRules.moreThanWiring(methods)) {
                active.add(name);
            }
        });
        return active;
    }

    /**
     * Everything that can be affected at boot: without the edges of methods that did not run at boot, and without the step
     * from views to a controller that was only created.
     */
    ReverseClosure.Reached atBoot(Collection<String> starts) {
        return atBootOnly.from(starts);
    }

    /** Also goes from the views of a controller to the controller, and thus to its tests. */
    public ReverseClosure.Reached withOwners(Collection<String> starts) {
        return withOwners.from(starts);
    }

    /** The edges that {@link #withOwners} follows from the node. */
    List<Edge> dependents(String node) {
        return withOwners.dependents(node);
    }

    /** What {@code node} depends on: the reverse of {@link #withOwners}. */
    public SortedSet<String> dependenciesOf(String node) {
        List<Edge> reversed = edges.stream().map(edge -> new Edge(edge.target(), edge.source(), edge.kind())).toList();
        return new ReverseClosure(List.of(reversed), Set.of()).from(Set.of(node)).nodes();
    }

    /** Nodes from the start of the walk to {@code node}. */
    public static List<String> path(ReverseClosure.Reached reached, String node) {
        LinkedList<String> path = new LinkedList<>(List.of(node));
        for (Edge edge : reached.path(node)) {
            path.addFirst(edge.target());
        }
        return new ArrayList<>(path);
    }

    /**
     * Precompiled pages. Test JVMs compile pages from their source, so these classes stand for the file and say nothing
     * themselves: only a change of the file counts.
     */
    static Set<String> pageClasses(List<DependencyGraph> graphs) {
        Set<String> pages = new TreeSet<>();
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (edge.kind().equals(EdgeKinds.GSP_CLASS) && edge.source().startsWith(NodeIds.CLASS)) {
                    pages.add(edge.source().substring(NodeIds.CLASS.length()));
                }
            }
        }
        return pages;
    }

    /** Source files of the classes of a graph. */
    public static Set<String> sources(DependencyGraph graph) {
        Set<String> result = new HashSet<>();
        for (ClassInfo info : graph.classes().values()) {
            if (info.sourceFile() != null) {
                result.add(info.sourceFile());
            }
        }
        for (Edge edge : graph.edges()) {
            if (edge.kind().equals(EdgeKinds.SOURCE)) {
                result.add(edge.target().substring(NodeIds.FILE.length()));
            }
        }
        return result;
    }

    /** Fully qualified name of the top-level class. */
    public static String topLevel(String internalName) {
        int simpleName = internalName.lastIndexOf('/') + 1;
        int nested = internalName.indexOf('$', simpleName + 1);
        return (nested < 0 ? internalName : internalName.substring(0, nested)).replace('/', '.');
    }

    static boolean isJvmSource(String path) {
        return JVM_SOURCES.contains(path.substring(path.lastIndexOf('.') + 1));
    }
}
