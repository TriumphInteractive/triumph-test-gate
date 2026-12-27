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

    private SortedSet<String> findUsers(Set<String> ofFile) {
        SortedSet<String> result = new TreeSet<>(ofFile);
        if (ofFile.isEmpty()) {
            return result;
        }
        Set<String> holders = new HashSet<>(ofFile);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (DependencyGraph graph : graphs) {
                for (ClassInfo info : graph.classes().values()) {
                    if (info.supertypes().stream().anyMatch(type -> holders.contains(ImpactGraph.topLevel(type)))) {
                        grew |= holders.add(ImpactGraph.topLevel(info.name()));
                    }
                }
            }
        }
        result.addAll(holders);
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (edge.source().startsWith(NodeIds.CLASS) && edge.target().startsWith(NodeIds.CLASS)
                        && holders.contains(unit(edge.target()))) {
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
