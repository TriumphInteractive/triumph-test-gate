package com.triumphinteractive.testgate.core.graph;

import java.util.Comparator;

/**
 * {@code source} depends on {@code target}: a change to {@code target} can affect {@code source}.
 *
 * <p>Impact analysis walks edges backwards, from changed targets to the tests that depend on them.
 */
public record Edge(String source, String target, String kind) implements Comparable<Edge> {

    private static final Comparator<Edge> ORDER =
            Comparator.comparing(Edge::source).thenComparing(Edge::target).thenComparing(Edge::kind);

    @Override
    public int compareTo(Edge other) {
        return ORDER.compare(this, other);
    }
}
