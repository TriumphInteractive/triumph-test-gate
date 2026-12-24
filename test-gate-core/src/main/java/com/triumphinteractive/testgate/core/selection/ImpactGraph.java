package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Edges of base graph, head graph, and coverage in the direction of impact: from a changed node to what depends on it.
 */
public final class ImpactGraph {

    static final String ROUTE_OWNER = "route-owner";
    private static final Set<String> JVM_SOURCES = Set.of("java", "groovy", "kt", "scala");

    private final Map<String, TreeSet<String>> dependents = new HashMap<>();
    private final Map<String, TreeSet<String>> dependentsWithOwners = new HashMap<>();

    /** @param coverage may be {@code null} */
    public ImpactGraph(List<DependencyGraph> graphs, CoverageBaseline coverage) {
        Set<String> tests = new TreeSet<>();
        for (DependencyGraph graph : graphs) {
            graph.tests().values().forEach(tests::addAll);
        }
        if (coverage != null) {
            coverage.inventory().values().forEach(classes -> tests.addAll(classes.keySet()));
            coverage.testCoverage().forEach((test, classes) -> {
                for (String name : classes) {
                    dependsOn(NodeIds.testNode(test), NodeIds.classNode(name));
                }
            });
        }
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (edge.kind().equals(ROUTE_OWNER)) {
                    dependentsWithOwners.computeIfAbsent(edge.source(), key -> new TreeSet<>()).add(edge.target());
                } else {
                    dependsOn(edge.source(), edge.target());
                }
            }
            for (ClassInfo info : graph.classes().values()) {
                String test = topLevel(info.name());
                if (tests.contains(test)) {
                    dependsOn(NodeIds.testNode(test), NodeIds.classNode(info.name()));
                }
                if (info.sourceFile() != null && !isJvmSource(info.sourceFile())) {
                    dependsOn(NodeIds.classNode(info.name()), NodeIds.fileNode(info.sourceFile()));
                }
            }
        }
    }

    private void dependsOn(String source, String target) {
        dependents.computeIfAbsent(target, key -> new TreeSet<>()).add(source);
        dependentsWithOwners.computeIfAbsent(target, key -> new TreeSet<>()).add(source);
    }

    /** Everything whose code can be affected, without the step from views to the controller that renders them. */
    DependencyWalk withoutOwners(Set<String> starts) {
        return new DependencyWalk(dependents, starts);
    }

    /** Also goes from the views of a controller to the controller, and thus to its tests. */
    public DependencyWalk withOwners(Set<String> starts) {
        return new DependencyWalk(dependentsWithOwners, starts);
    }

    /** What {@code node} depends on: the reverse of {@link #withOwners}. */
    public DependencyWalk dependenciesOf(String node) {
        Map<String, TreeSet<String>> dependencies = new HashMap<>();
        dependentsWithOwners.forEach((target, sources) -> sources.forEach(
                source -> dependencies.computeIfAbsent(source, key -> new TreeSet<>()).add(target)));
        return new DependencyWalk(dependencies, Set.of(node));
    }

    SortedSet<String> directDependents(String node) {
        return dependents.getOrDefault(node, new TreeSet<>());
    }

    /** Fully qualified name of the top-level class. */
    static String topLevel(String internalName) {
        int simpleName = internalName.lastIndexOf('/') + 1;
        int nested = internalName.indexOf('$', simpleName + 1);
        return (nested < 0 ? internalName : internalName.substring(0, nested)).replace('/', '.');
    }

    static boolean isJvmSource(String path) {
        return JVM_SOURCES.contains(path.substring(path.lastIndexOf('.') + 1));
    }
}
