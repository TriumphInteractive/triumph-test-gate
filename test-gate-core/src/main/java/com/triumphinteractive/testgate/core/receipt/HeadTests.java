package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.TestDiscovery;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** What the graph of this run says about a test that the baseline has: whether it is still there, and who inherits it. */
final class HeadTests {

    /** What became of a test that a class of the baseline ran. */
    enum Fate {
        /** The sources have the test, so an edit did not remove it. */
        PRESENT,
        /** The sources do not have the test any more. */
        GONE,
        /** The name in the reports does not say which method it is, or the test can come from a library. */
        UNKNOWN
    }

    private final DependencyGraph graph;
    private final SortedSet<String> tests = new TreeSet<>();
    private final Map<String, SortedMap<String, ClassInfo>> families = new HashMap<>();
    private final Map<String, SortedMap<String, ClassInfo>> lineages = new HashMap<>();

    HeadTests(DependencyGraph graph) {
        this.graph = graph;
        graph.tests().values().forEach(tests::addAll);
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

    /** The test classes that have the class in their family, so that they can run its tests. */
    List<String> heirs(String test) {
        return tests.stream().filter(other -> !other.equals(test) && family(other).containsKey(internal(test)))
                .toList();
    }

    /** Whether {@code type} is a subclass of {@code ancestor}, at any depth. */
    boolean inherits(String type, String ancestor) {
        return !type.equals(ancestor) && lineage(type).containsKey(internal(ancestor));
    }

    /** Whether a test name of a report is a method without parameters of the class or of a type that it inherits. */
    boolean declares(String reportedClass, String name) {
        String method = (name.endsWith("()") ? name.substring(0, name.length() - 2) : name) + "()V";
        return lineage(reportedClass).values().stream().anyMatch(type -> type.methodDigests().containsKey(method));
    }

    Fate fate(String test, String reportedClass, String name) {
        if (!hasClass(reportedClass)) {
            // Another class can be one of a library.
            return reportedClass.equals(test) || reportedClass.startsWith(test + "$") ? Fate.GONE : Fate.UNKNOWN;
        }
        if (!family(test).containsKey(internal(reportedClass))) {
            return Fate.UNKNOWN;
        }
        if (declares(reportedClass, name)) {
            return Fate.PRESENT;
        }
        Collection<ClassInfo> lineage = lineage(reportedClass).values();
        if (lineage.stream().flatMap(type -> type.supertypes().stream())
                .anyMatch(type -> !graph.classes().containsKey(type) && TestDiscovery.canDeclareTests(type))) {
            return Fate.UNKNOWN;
        }
        // JUnit Jupiter names a method without parameters like this. Spock names a feature by its text.
        boolean namesAMethod = name.endsWith("()") && lineage.stream().flatMap(
                type -> type.methodDigests().keySet().stream()).noneMatch(method -> method.startsWith("$spock_"));
        return namesAMethod || lineage.stream().noneMatch(TestDiscovery::marksTests) ? Fate.GONE : Fate.UNKNOWN;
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
