package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.Arrays;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Builds a graph step by step. */
public final class GraphFixture {

    public final SortedMap<String, ClassInfo> classes = new TreeMap<>();
    public final SortedSet<Edge> edges = new TreeSet<>();
    public final SortedMap<String, SortedSet<String>> tests = new TreeMap<>();
    public final SortedSet<String> undecided = new TreeSet<>();
    public final SortedSet<String> files = new TreeSet<>();
    public final SortedMap<String, String> unanalyzable = new TreeMap<>();
    public final SortedMap<String, String> unknownUsers = new TreeMap<>();

    public static ClassInfo classInfo(String name, String source, String shape, SortedMap<String, String> methods,
            SortedSet<String> supertypes, SortedSet<String> annotations, boolean interfaceType, boolean test) {
        return new ClassInfo(name, source, shape, methods, supertypes, annotations, interfaceType, test, false, set(),
                null, set());
    }

    public GraphFixture features(String name, String... features) {
        ClassInfo old = classes.get(name);
        return replace(new ClassInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), old.supertypes(),
                old.annotations(), old.interfaceType(), old.testClass(), old.abstractType(), set(features),
                old.concreteShapeDigest(), old.fields()));
    }

    public GraphFixture fields(String name, String... fields) {
        ClassInfo old = classes.get(name);
        return replace(new ClassInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), old.supertypes(),
                old.annotations(), old.interfaceType(), old.testClass(), old.abstractType(), old.spockFeatures(),
                old.concreteShapeDigest(), set(fields)));
    }

    public GraphFixture production(String name, String... methods) {
        return put(name, "src/main/java/" + name.replaceAll("\\$.*", "") + ".java", false, methods);
    }

    /** Adds a class with one method {@code test()V} that uses the given classes. */
    public GraphFixture test(String task, String name, String... uses) {
        put(name, "src/test/java/" + name + ".java", true, "test()V=1");
        tests.computeIfAbsent(task, key -> new TreeSet<>()).add(name.replace('/', '.'));
        edge(NodeIds.testNode(name.replace('/', '.')), NodeIds.classNode(name), "test");
        return uses(name, uses);
    }

    public GraphFixture uses(String name, String... uses) {
        for (String used : uses) {
            edge(NodeIds.classNode(name), NodeIds.classNode(used), "reference");
        }
        return this;
    }

    public GraphFixture edge(String source, String target, String kind) {
        edges.add(new Edge(source, target, kind));
        return this;
    }

    /** @param methods {@code name+descriptor=digest} */
    public GraphFixture put(String name, String source, boolean test, String... methods) {
        SortedMap<String, String> digests = new TreeMap<>();
        for (String method : methods) {
            digests.put(method.substring(0, method.lastIndexOf('=')), method.substring(method.lastIndexOf('=') + 1));
        }
        classes.put(name, classInfo(name, source, "shape", digests, set("java/lang/Object"), set(), false, test));
        return this;
    }

    public GraphFixture makeAbstract(String name) {
        ClassInfo old = classes.get(name);
        return replace(new ClassInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), old.supertypes(),
                old.annotations(), old.interfaceType(), old.testClass(), true, old.spockFeatures(), old.shapeDigest(),
                old.fields()));
    }

    public GraphFixture body(String name, String method, String digest) {
        ClassInfo old = classes.get(name);
        SortedMap<String, String> digests = new TreeMap<>(old.methodDigests());
        digests.put(method, digest);
        return replace(classInfo(name, old.sourceFile(), old.shapeDigest(), digests, old.supertypes(),
                old.annotations(), old.interfaceType(), old.testClass()));
    }

    public GraphFixture shape(String name, String digest) {
        ClassInfo old = classes.get(name);
        return replace(classInfo(name, old.sourceFile(), digest, old.methodDigests(), old.supertypes(),
                old.annotations(), old.interfaceType(), old.testClass()));
    }

    public GraphFixture annotate(String name, String... annotations) {
        ClassInfo old = classes.get(name);
        return replace(classInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), old.supertypes(),
                set(annotations), old.interfaceType(), old.testClass()));
    }

    public GraphFixture supertypes(String name, String... supertypes) {
        ClassInfo old = classes.get(name);
        return replace(classInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), set(supertypes),
                old.annotations(), old.interfaceType(), old.testClass()));
    }

    public GraphFixture interfaceType(String name) {
        ClassInfo old = classes.get(name);
        return replace(classInfo(name, old.sourceFile(), old.shapeDigest(), old.methodDigests(), old.supertypes(),
                old.annotations(), true, old.testClass()));
    }

    /** Removes the class, its edges, and its test. */
    public GraphFixture remove(String name) {
        classes.remove(name);
        String test = name.replace('/', '.');
        edges.removeIf(edge -> edge.source().equals(NodeIds.classNode(name))
                || edge.target().equals(NodeIds.classNode(name)) || edge.source().equals(NodeIds.testNode(test)));
        tests.values().forEach(inTask -> inTask.remove(test));
        undecided.remove(test);
        return this;
    }

    public GraphFixture copy() {
        GraphFixture copy = new GraphFixture();
        copy.classes.putAll(classes);
        copy.edges.addAll(edges);
        tests.forEach((task, inTask) -> copy.tests.put(task, new TreeSet<>(inTask)));
        copy.undecided.addAll(undecided);
        copy.files.addAll(files);
        copy.unanalyzable.putAll(unanalyzable);
        copy.unknownUsers.putAll(unknownUsers);
        return copy;
    }

    public DependencyGraph data(String commit) {
        return new DependencyGraph(commit, "sources", classes, edges, tests, undecided, files, unanalyzable,
                unknownUsers, new TreeSet<>());
    }

    public static SortedSet<String> set(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }

    private GraphFixture replace(ClassInfo info) {
        classes.put(info.name(), info);
        return this;
    }
}
