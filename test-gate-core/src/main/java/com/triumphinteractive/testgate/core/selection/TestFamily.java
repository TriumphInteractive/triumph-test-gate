package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.TestDiscovery;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The project classes that decide which tests a test class has: the class, its nested classes, and their base classes,
 * interfaces, and annotations.
 */
public final class TestFamily {

    private final String test;
    private final DependencyGraph current;
    private final DependencyGraph recorded;
    private final SortedMap<String, ClassInfo> head;
    private final SortedMap<String, ClassInfo> base;

    public TestFamily(String test, DependencyGraph base, DependencyGraph head) {
        this.test = test;
        this.recorded = base;
        this.current = head;
        this.base = members(test, base);
        this.head = members(test, head);
    }

    /** A named edit broke every route to this class, through inheritance or explicit suite membership. */
    public boolean lostMember(String reported, Predicate<String> edited) {
        String name = reported.replace('.', '/');
        String member = NodeIds.classNode(name);
        if (head.containsKey(name) || selects(current, member, edge -> true)) {
            return false;
        }
        if (base.containsKey(name) && Stream.concat(base.values().stream(), head.values().stream())
                .noneMatch(info -> edited.test(info.sourceFile()))) {
            return false;
        }
        // No old path may survive if we only remove edges from suites with named edits.
        return (base.containsKey(name) || selects(recorded, member, edge -> true))
                && !selects(recorded, member, edge -> {
                    ClassInfo suite = recorded.classes().get(edge.source().substring(NodeIds.CLASS.length()));
                    return current.edges().contains(edge) || suite == null || !edited.test(suite.sourceFile());
                });
    }

    private boolean selects(DependencyGraph graph, String target, Predicate<Edge> follow) {
        String runner = test.replace('.', '/');
        ArrayDeque<String> open = new ArrayDeque<>(List.of(NodeIds.classNode(runner)));
        // The report groups static nested suites under their enclosing class too.
        graph.classes().subMap(runner + "$", runner + "%").keySet().forEach(name -> open.add(NodeIds.classNode(name)));
        Set<String> seen = new HashSet<>();
        while (!open.isEmpty()) {
            String node = open.remove();
            if (!seen.add(node)) {
                continue;
            }
            for (Edge edge : graph.edges().tailSet(new Edge(node, "", ""))) {
                if (!edge.source().equals(node)) {
                    break;
                }
                if (edge.kind().equals(EdgeKinds.SUITE_MEMBER) && follow.test(edge)) {
                    if (edge.target().equals(target) || target.startsWith(edge.target() + "$")) {
                        return true;
                    }
                    open.add(edge.target());
                }
            }
        }
        return false;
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

    /**
     * Whether a class that no test task runs any more left tests behind: it or a part of its family still has some,
     * or it has a base class or an interface from a library that can declare some, and no test class has it in its
     * family. An abstract class without a subclass is the case that this is for.
     */
    public static boolean leftTestsBehind(String test, DependencyGraph head) {
        SortedMap<String, ClassInfo> family = members(test, head);
        String name = test.replace('.', '/');
        return (family.values().stream().anyMatch(TestDiscovery::marksTests) || inheritsFromALibrary(name, head))
                && head.tests().values().stream().flatMap(Collection::stream).distinct()
                        .noneMatch(other -> members(other, head).containsKey(name));
    }

    private static boolean inheritsFromALibrary(String name, DependencyGraph graph) {
        ArrayDeque<String> open = new ArrayDeque<>(List.of(name));
        Set<String> seen = new HashSet<>();
        while (!open.isEmpty()) {
            String type = open.remove();
            ClassInfo info = graph.classes().get(type);
            if (info == null && TestDiscovery.canDeclareTests(type)) {
                return true;
            }
            if (info != null && seen.add(type)) {
                open.addAll(info.supertypes());
            }
        }
        return false;
    }

    /** Also the private ones that the shape leaves out, but not what the compiler made. */
    private static Set<String> ownMethods(ClassInfo info) {
        return info.methodDigests().keySet().stream().filter(method -> method.lastIndexOf('$', method.indexOf('(')) < 0)
                .collect(Collectors.toSet());
    }

    boolean sameShapes() {
        return base.keySet().equals(head.keySet()) && head.values().stream()
                .allMatch(info -> base.get(info.name()).shapeDigest().equals(info.shapeDigest())
                        && ownMethods(base.get(info.name())).equals(ownMethods(info)));
    }

    boolean sameBodies() {
        return base.keySet().equals(head.keySet()) && head.values().stream()
                .allMatch(info -> base.get(info.name()).methodDigests().equals(info.methodDigests()));
    }
}
