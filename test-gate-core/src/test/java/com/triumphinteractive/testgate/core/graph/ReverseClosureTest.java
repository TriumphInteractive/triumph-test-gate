package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ReverseClosureTest {

    private static final Edge TEST_TO_A = new Edge("t", "a", "k");
    private static final Edge TEST_TO_B = new Edge("t", "b", "k");
    private static final Edge A_TO_X = new Edge("a", "x", "k");
    private static final Edge B_TO_X = new Edge("b", "x", "k");
    private static final Edge X_TO_T = new Edge("x", "t", "k");

    @Test
    void walksSeveralEdgeSetsAndCycles() {
        ReverseClosure closure = new ReverseClosure(List.of(List.of(TEST_TO_A), List.of(A_TO_X, X_TO_T)), Set.of());
        assertEquals(Set.of("x", "a", "t"), closure.from(Set.of("x")).nodes());
        assertEquals(List.of(TEST_TO_A, A_TO_X), closure.from(Set.of("x")).path("t"));
        assertEquals(List.of(), closure.from(Set.of("x")).path("x"));
        assertEquals(Set.of("unknown"), closure.from(Set.of("unknown")).nodes());
    }

    @Test
    void tiesDoNotDependOnTheOrderOfEdges() {
        Edge otherKind = new Edge("t", "a", "j");
        List<Edge> edges = List.of(TEST_TO_B, B_TO_X, TEST_TO_A, otherKind, A_TO_X);
        for (List<Edge> order : List.of(edges, edges.reversed())) {
            assertEquals(List.of(otherKind, A_TO_X),
                    new ReverseClosure(List.of(order), Set.of()).from(Set.of("x")).path("t"));
        }
        assertEquals(List.of(TEST_TO_B), new ReverseClosure(List.of(edges), Set.of()).from(Set.of("x", "b")).path("t"));
    }

    @Test
    void skippedKindsAreInvisible() {
        ReverseClosure.Reached reached = new ReverseClosure(
                List.of(List.of(new Edge("route:r", "x", EdgeKinds.ROUTE_OWNER), A_TO_X)), Set.of(EdgeKinds.ROUTE_OWNER))
                .from(Set.of("x"));
        assertFalse(reached.contains("route:r"));
        assertThrows(IllegalArgumentException.class, () -> reached.path("route:r"));
    }
}
