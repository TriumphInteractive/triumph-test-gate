package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.ArrayDeque;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The project classes that decide which tests a test class has: the class, its nested classes, and their base classes,
 * interfaces, and annotations.
 */
public final class TestFamily {

    private final SortedMap<String, ClassInfo> head;
    private final SortedMap<String, ClassInfo> base;

    public TestFamily(String test, DependencyGraph base, DependencyGraph head) {
        this.base = members(test, base);
        this.head = members(test, head);
    }

    public static SortedMap<String, ClassInfo> members(String test, DependencyGraph graph) {
        String name = test.replace('.', '/');
        ArrayDeque<String> open = new ArrayDeque<>();
        open.add(name);
        // Discovery records every container, including @Nested classes of any superclass. Keep generated
        // companions (for example Groovy closures) and classes of engines unknown to discovery too.
        String node = NodeIds.testNode(test);
        for (Edge edge : graph.edges().tailSet(new Edge(node, "", ""))) {
            if (!edge.source().equals(node)) {
                break;
            }
            if (edge.kind().equals(EdgeKinds.TEST) && edge.target().startsWith(NodeIds.CLASS)) {
                open.add(edge.target().substring(NodeIds.CLASS.length()));
            }
        }
        SortedMap<String, ClassInfo> members = new TreeMap<>();
        while (!open.isEmpty()) {
            ClassInfo info = graph.classes().get(open.remove());
            if (info != null && members.putIfAbsent(info.name(), info) == null) {
                open.addAll(info.supertypes());
                open.addAll(info.annotations());
                open.addAll(graph.classes().subMap(info.name() + "$", info.name() + "%").keySet());
            }
        }
        return members;
    }

    boolean sameShapes() {
        return base.keySet().equals(head.keySet()) && head.values().stream()
                .allMatch(info -> base.get(info.name()).shapeDigest().equals(info.shapeDigest()));
    }

    boolean sameBodies() {
        return base.keySet().equals(head.keySet()) && head.values().stream()
                .allMatch(info -> base.get(info.name()).methodDigests().equals(info.methodDigests()));
    }
}
