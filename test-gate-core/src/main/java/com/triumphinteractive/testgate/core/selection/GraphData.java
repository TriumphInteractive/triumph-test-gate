package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * A graph with the two members of {@code graph.json} that {@link DependencyGraph} does not have yet.
 *
 * @param files        files that contributors declared
 * @param unanalyzable file to the reason why it could not be analyzed
 */
public record GraphData(DependencyGraph graph, SortedSet<String> files, SortedMap<String, String> unanalyzable) {
}
