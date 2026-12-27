package com.triumphinteractive.testgate.core.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds everything that depends on a set of nodes. The index is built once and can answer any number of walks.
 */
public final class ReverseClosure {

    private final Map<String, List<Edge>> dependents = new HashMap<>();

    /**
     * @param edgeSets     walked as one graph, for example the edges of base, head, and coverage
     * @param skippedKinds edges of these kinds do not exist for the walk
     */
    public ReverseClosure(Collection<? extends Collection<Edge>> edgeSets, Set<String> skippedKinds) {
        for (Collection<Edge> edges : edgeSets) {
            for (Edge edge : edges) {
                if (!skippedKinds.contains(edge.kind())) {
                    dependents.computeIfAbsent(edge.target(), key -> new ArrayList<>()).add(edge);
                }
            }
        }
        dependents.values().forEach(Collections::sort);
    }

    /** The edges that end at the node, in order. */
    public List<Edge> dependents(String node) {
        return Collections.unmodifiableList(dependents.getOrDefault(node, List.of()));
    }

    /** Walks backwards from the nodes. The start nodes count as reached, also if no edge mentions them. */
    public Reached from(Collection<String> starts) {
        // Whole levels in node order: of several shortest paths, the one through the smallest nodes and kinds wins.
        SortedMap<String, Edge> next = new TreeMap<>();
        starts.forEach(start -> next.put(start, null));
        SortedMap<String, Edge> reached = new TreeMap<>(next);
        SortedSet<String> level = new TreeSet<>(starts);
        while (!level.isEmpty()) {
            SortedSet<String> following = new TreeSet<>();
            for (String node : level) {
                for (Edge edge : dependents.getOrDefault(node, List.of())) {
                    if (!reached.containsKey(edge.source())) {
                        reached.put(edge.source(), edge);
                        following.add(edge.source());
                    }
                }
            }
            level = following;
        }
        return new Reached(reached);
    }

    /** Result of one walk. */
    public static final class Reached {

        private final SortedMap<String, Edge> steps;

        private Reached(SortedMap<String, Edge> steps) {
            this.steps = steps;
        }

        /** All reached nodes, including the start nodes. */
        public SortedSet<String> nodes() {
            return Collections.unmodifiableSortedSet(new TreeSet<>(steps.keySet()));
        }

        public boolean contains(String node) {
            return steps.containsKey(node);
        }

        /**
         * A shortest path in dependency direction: the first edge starts at {@code node}, the last one ends at a start
         * node of the walk. Empty for a start node.
         */
        public List<Edge> path(String node) {
            if (!steps.containsKey(node)) {
                throw new IllegalArgumentException("Not reached: " + node);
            }
            List<Edge> path = new ArrayList<>();
            for (Edge step = steps.get(node); step != null; step = steps.get(step.target())) {
                path.add(step);
            }
            return path;
        }
    }
}
