package com.triumphinteractive.testgate.core.selection;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Breadth-first walk from several start nodes; remembers a shortest path to every node that it reaches. */
public final class DependencyWalk {

    private final Map<String, String> cameFrom = new LinkedHashMap<>();

    public DependencyWalk(Map<String, ? extends SortedSet<String>> next, Collection<String> starts) {
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (String start : new TreeSet<>(starts)) {
            cameFrom.put(start, null);
            queue.add(start);
        }
        while (!queue.isEmpty()) {
            String node = queue.remove();
            SortedSet<String> following = next.get(node);
            if (following == null) {
                continue;
            }
            for (String other : following) {
                if (!cameFrom.containsKey(other)) {
                    cameFrom.put(other, node);
                    queue.add(other);
                }
            }
        }
    }

    public boolean reaches(String node) {
        return cameFrom.containsKey(node);
    }

    public Set<String> reached() {
        return Collections.unmodifiableSet(cameFrom.keySet());
    }

    public List<String> path(String node) {
        LinkedList<String> path = new LinkedList<>();
        for (String at = node; at != null; at = cameFrom.get(at)) {
            path.addFirst(at);
        }
        return List.copyOf(path);
    }
}
