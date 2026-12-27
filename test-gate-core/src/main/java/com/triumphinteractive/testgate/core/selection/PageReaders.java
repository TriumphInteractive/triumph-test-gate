package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The classes that may read a page as text (edges of the kind {@code reads}). They count by their top-level classes,
 * named with dots.
 */
final class PageReaders {

    private final List<DependencyGraph> graphs;
    private final Map<String, Set<String>> readers = new HashMap<>();
    /** By the readers, because a class that names the directory of the views reads each page. */
    private final Map<Set<String>, SortedSet<String>> users = new HashMap<>();
    private final Map<Set<String>, Set<String>> holders = new HashMap<>();

    PageReaders(List<DependencyGraph> graphs) {
        this.graphs = graphs;
    }

    /** Takes an edge of a graph if it says that a class reads a file. */
    void add(Edge edge) {
        if (edge.kind().equals(EdgeKinds.READS)) {
            readers.computeIfAbsent(edge.target(), key -> new HashSet<>()).add(unit(edge.source()));
        }
    }

    Set<String> of(String fileNode) {
        return readers.getOrDefault(fileNode, Set.of());
    }

    /**
     * The readers of a file, the classes that inherit from them, and the classes that refer to one of these directly. A
     * reader may only hold the path in a field. The class that uses the field then reads the page, and nothing of the
     * reader runs, but it has such a reference.
     */
    SortedSet<String> usersOf(String fileNode) {
        return users.computeIfAbsent(of(fileNode), this::findUsers);
    }

    /** The readers of a file and the classes that inherit from them. */
    Set<String> holdersOf(String fileNode) {
        return holders.computeIfAbsent(of(fileNode), this::findHolders);
    }

    private Set<String> findHolders(Set<String> ofFile) {
        Set<String> result = new HashSet<>(ofFile);
        boolean grew = !ofFile.isEmpty();
        while (grew) {
            grew = false;
            for (DependencyGraph graph : graphs) {
                for (ClassInfo info : graph.classes().values()) {
                    if (info.supertypes().stream().anyMatch(type -> result.contains(ImpactGraph.topLevel(type)))) {
                        grew |= result.add(ImpactGraph.topLevel(info.name()));
                    }
                }
            }
        }
        return result;
    }

    private SortedSet<String> findUsers(Set<String> ofFile) {
        Set<String> held = holders.computeIfAbsent(ofFile, this::findHolders);
        SortedSet<String> result = new TreeSet<>(held);
        if (held.isEmpty()) {
            return result;
        }
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (edge.source().startsWith(NodeIds.CLASS) && edge.target().startsWith(NodeIds.CLASS)
                        && held.contains(unit(edge.target()))) {
                    result.add(unit(edge.source()));
                }
            }
        }
        return result;
    }

    private static String unit(String classNode) {
        return ImpactGraph.topLevel(classNode.substring(NodeIds.CLASS.length()));
    }
}
