package com.triumphinteractive.testgate.core.graph;

import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Static graph of one commit.
 *
 * @param commitSha commit that the classes were compiled from, or {@code null} for a dirty working tree
 * @param classes   by internal name
 * @param tests     test task path to the fully qualified names of its top-level test classes
 */
public record DependencyGraph(
        String commitSha,
        SortedMap<String, ClassInfo> classes,
        SortedSet<Edge> edges,
        SortedMap<String, SortedSet<String>> tests) {

    public static final int SCHEMA_VERSION = 1;
}
