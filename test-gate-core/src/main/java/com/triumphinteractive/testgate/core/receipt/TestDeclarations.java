package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.TestDiscovery;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.objectweb.asm.Type;

/** What the graph of this run says about a test that the baseline has: whether it is still there, and who inherits it. */
final class HeadTests {

    private final DependencyGraph graph;
    private final SortedSet<String> tests = new TreeSet<>();
    private final Map<String, SortedMap<String, ClassInfo>> families = new HashMap<>();
    private final Map<String, SortedMap<String, ClassInfo>> lineages = new HashMap<>();

    HeadTests(DependencyGraph graph) {
        this.graph = graph;
        graph.tests().values().forEach(tests::addAll);
    }

    boolean isAbstract(String test) {
        ClassInfo info = graph.classes().get(internal(test));
        return info != null && info.abstractType();
    }

    boolean isTest(String test) {
        return tests.contains(test);
    }

    boolean isTest(String task, String test) {
        return graph.tests().getOrDefault(task, new TreeSet<>()).contains(test);
    }

    boolean hasClass(String name) {
        return graph.classes().containsKey(internal(name));
    }

    SortedMap<String, ClassInfo> family(String test) {
        return families.computeIfAbsent(test, name -> TestFamily.members(name, graph));
    }

    /** The top-level owners that can run tests inherited from the class. */
    List<String> heirs(String test) {
        return tests.stream().filter(other -> family(other).keySet().stream().map(name -> name.replace('/', '.'))
                .anyMatch(type -> !isAbstract(type) && inherits(type, test)))
                .toList();
    }

    /** Whether {@code type} is a subclass of {@code ancestor}, at any depth. */
    boolean inherits(String type, String ancestor) {
        return !type.equals(ancestor) && lineage(type).containsKey(internal(ancestor));
    }

    /** Jupiter names methods by simple parameter types. Vintage reports a plain method without parentheses. */
    boolean declares(String reportedClass, String name) {
        var classes = lineage(reportedClass).values();
        if (classes.stream().anyMatch(type -> !type.spockFeatures().isEmpty()
                || type.annotations().contains("org/spockframework/runtime/model/SpecMetadata"))) {
            return classes.stream().anyMatch(type -> type.spockFeatures().contains(name));
        }
        return classes.stream().anyMatch(type -> type.methodDigests().keySet().stream()
                .anyMatch(method -> matches(method, name)));
    }

    boolean selects(String suite, String member) {
        return graph.edges().contains(new Edge(NodeIds.classNode(internal(suite)), NodeIds.classNode(internal(member)),
                EdgeKinds.SUITE_MEMBER));
    }

    boolean inheritsLibraryTests(String type) {
        return lineage(type).values().stream().flatMap(info -> info.supertypes().stream())
                .anyMatch(parent -> !graph.classes().containsKey(parent) && TestDiscovery.canDeclareTests(parent));
    }

    /** A nested test inherited inside another class has that outer class as owner in the inventory. */
    String soleHeir(String owner, String parent) {
        if (inherits(owner, parent)) {
            return owner;
        }
        List<String> nested = family(owner).keySet().stream().map(type -> type.replace('/', '.'))
                .filter(type -> type.startsWith(owner + "$") && !isAbstract(type) && inherits(type, parent)).toList();
        return nested.size() == 1 ? nested.get(0) : null;
    }

    private static boolean matches(String method, String name) {
        int start = method.indexOf('(');
        if (start < 0 || !name.startsWith(method.substring(0, start))) {
            return false;
        }
        if (name.length() == start) {
            return method.endsWith("()V");
        }
        String parameters = Arrays.stream(Type.getArgumentTypes(method.substring(start))).map(Type::getClassName)
                .map(type -> type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1))
                .collect(Collectors.joining(", ", "(", ")"));
        return name.substring(start).equals(parameters);
    }

    /** The class with its supertypes and annotations, as far as they are classes of the project. */
    private SortedMap<String, ClassInfo> lineage(String type) {
        SortedMap<String, ClassInfo> known = lineages.get(type);
        if (known != null) {
            return known;
        }
        SortedMap<String, ClassInfo> lineage = new TreeMap<>();
        ArrayDeque<String> open = new ArrayDeque<>(List.of(internal(type)));
        while (!open.isEmpty()) {
            ClassInfo info = graph.classes().get(open.remove());
            if (info != null && lineage.putIfAbsent(info.name(), info) == null) {
                open.addAll(info.supertypes());
                open.addAll(info.annotations());
            }
        }
        lineages.put(type, lineage);
        return lineage;
    }

    private static String internal(String name) {
        return name.replace('.', '/');
    }
}
