package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.ArrayDeque;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The project classes that decide which tests a test class has: the class, its nested classes, and their base classes,
 * interfaces, and annotations.
 */
public final class TestFamily {

    private final SortedMap<String, ClassInfo> head;
    private final DependencyGraph base;

    public TestFamily(String test, DependencyGraph base, DependencyGraph head) {
        this.base = base;
        this.head = members(test, head);
    }

    public static SortedMap<String, ClassInfo> members(String test, DependencyGraph graph) {
        String name = test.replace('.', '/');
        ArrayDeque<String> open = new ArrayDeque<>();
        open.add(name);
        open.addAll(graph.classes().subMap(name + "$", name + "%").keySet());
        SortedMap<String, ClassInfo> members = new TreeMap<>();
        while (!open.isEmpty()) {
            ClassInfo info = graph.classes().get(open.remove());
            if (info != null && members.putIfAbsent(info.name(), info) == null) {
                open.addAll(info.supertypes());
                open.addAll(info.annotations());
            }
        }
        return members;
    }

    boolean sameShapes() {
        return head.values().stream().allMatch(info -> {
            ClassInfo before = base.classes().get(info.name());
            return before != null && before.shapeDigest().equals(info.shapeDigest());
        });
    }

    boolean sameBodies() {
        return head.values().stream().allMatch(info -> {
            ClassInfo before = base.classes().get(info.name());
            return before != null && before.methodDigests().equals(info.methodDigests());
        });
    }
}
