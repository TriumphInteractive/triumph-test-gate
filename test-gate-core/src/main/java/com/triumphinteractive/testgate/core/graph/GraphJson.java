package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Canonical {@code graph.json}. Reading accepts exactly what writing produces: a missing or unknown member, a wrong
 * type, an unsorted or duplicate array item, or another schema version is a {@link JsonException}.
 *
 * <p>Edges are stored as source to kind to targets.
 */
public final class GraphJson {

    private static final Set<String> MEMBERS =
            Set.of("schemaVersion", "commitSha", "sourcesDigest", "classes", "edges", "tests", "undecidedTests",
                    "declaredFiles", "unanalyzableFiles", "unknownUsers");
    private static final Set<String> CLASS_MEMBERS = Set.of("sourceFile", "shapeDigest", "methodDigests",
            "supertypes", "annotations", "interfaceType", "testClass", "abstractType", "spockFeatures",
            "concreteShapeDigest", "fields");

    private GraphJson() {
    }

    public static String write(DependencyGraph graph) {
        return CanonicalJson.write(toJson(graph));
    }

    public static void writeFile(Path file, DependencyGraph graph) throws IOException {
        CanonicalJson.writeFile(file, toJson(graph));
    }

    public static DependencyGraph parse(String text) {
        return fromJson(CanonicalJson.parseObject(text));
    }

    public static DependencyGraph readFile(Path file) throws IOException {
        return fromJson(CanonicalJson.readFile(file));
    }

    private static Map<String, Object> toJson(DependencyGraph graph) {
        Map<String, Object> classes = new TreeMap<>();
        graph.classes().forEach((name, info) -> {
            if (!name.equals(info.name())) {
                throw new IllegalArgumentException("Class " + info.name() + " is stored as " + name);
            }
            Map<String, Object> item = new TreeMap<>();
            item.put("sourceFile", info.sourceFile());
            item.put("shapeDigest", info.shapeDigest());
            item.put("concreteShapeDigest", info.concreteShapeDigest());
            item.put("methodDigests", info.methodDigests());
            item.put("fields", info.fields());
            item.put("supertypes", new TreeSet<>(info.supertypes()));
            item.put("annotations", new TreeSet<>(info.annotations()));
            item.put("interfaceType", info.interfaceType());
            item.put("abstractType", info.abstractType());
            item.put("spockFeatures", info.spockFeatures());
            item.put("testClass", info.testClass());
            classes.put(name, item);
        });
        Map<String, Map<String, SortedSet<String>>> edges = new TreeMap<>();
        for (Edge edge : graph.edges()) {
            edges.computeIfAbsent(edge.source(), key -> new TreeMap<>())
                    .computeIfAbsent(edge.kind(), key -> new TreeSet<>())
                    .add(edge.target());
        }
        Map<String, Object> tests = new TreeMap<>();
        graph.tests().forEach((task, names) -> tests.put(task, new TreeSet<>(names)));

        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", DependencyGraph.SCHEMA_VERSION);
        json.put("commitSha", graph.commitSha());
        json.put("sourcesDigest", graph.sourcesDigest());
        json.put("classes", classes);
        json.put("edges", edges);
        json.put("tests", tests);
        json.put("undecidedTests", new TreeSet<>(graph.undecidedTests()));
        json.put("declaredFiles", new TreeSet<>(graph.declaredFiles()));
        json.put("unanalyzableFiles", graph.unanalyzableFiles());
        json.put("unknownUsers", graph.unknownUsers());
        return json;
    }

    private static DependencyGraph fromJson(Map<String, Object> json) {
        // The version comes first, so that a document of another version is reported as such.
        long version = CanonicalJson.number(json.get("schemaVersion"), "schemaVersion");
        if (version != DependencyGraph.SCHEMA_VERSION) {
            throw new JsonException("Unsupported schemaVersion " + version + " of the graph, this version of the gate reads "
                    + DependencyGraph.SCHEMA_VERSION + ".");
        }
        members(json, MEMBERS, "document");

        SortedMap<String, ClassInfo> classes = new TreeMap<>();
        CanonicalJson.object(json.get("classes"), "classes").forEach((name, value) -> {
            Map<String, Object> item = CanonicalJson.object(value, name);
            members(item, CLASS_MEMBERS, name);
            classes.put(name, new ClassInfo(
                    name,
                    nullableString(item.get("sourceFile"), name + ".sourceFile"),
                    CanonicalJson.string(item.get("shapeDigest"), name + ".shapeDigest"),
                    stringMap(item.get("methodDigests"), name + ".methodDigests"),
                    sorted(item.get("supertypes"), name + ".supertypes"),
                    sorted(item.get("annotations"), name + ".annotations"),
                    CanonicalJson.bool(item.get("interfaceType"), name + ".interfaceType"),
                    CanonicalJson.bool(item.get("testClass"), name + ".testClass"),
                    CanonicalJson.bool(item.get("abstractType"), name + ".abstractType"),
                    sorted(item.get("spockFeatures"), name + ".spockFeatures"),
                    nullableString(item.get("concreteShapeDigest"), name + ".concreteShapeDigest"),
                    sorted(item.get("fields"), name + ".fields")));
        });

        List<Edge> edges = new ArrayList<>();
        CanonicalJson.object(json.get("edges"), "edges").forEach((source, value) -> {
            Map<String, Object> kinds = CanonicalJson.object(value, source);
            nonEmpty(kinds.isEmpty(), source);
            kinds.forEach((kind, targets) -> {
                SortedSet<String> nodes = sorted(targets, source + "." + kind);
                nonEmpty(nodes.isEmpty(), source + "." + kind);
                nodes.forEach(target -> edges.add(new Edge(source, target, kind)));
            });
        });

        SortedMap<String, SortedSet<String>> tests = new TreeMap<>();
        CanonicalJson.object(json.get("tests"), "tests")
                .forEach((task, names) -> tests.put(task, sorted(names, "tests." + task)));

        SortedSet<String> undecided = sorted(json.get("undecidedTests"), "undecidedTests");
        for (String test : undecided) {
            if (tests.values().stream().noneMatch(names -> names.contains(test))) {
                throw new JsonException("'undecidedTests' has '" + test + "', which 'tests' does not have");
            }
        }

        return new DependencyGraph(
                nullableString(json.get("commitSha"), "commitSha"),
                CanonicalJson.string(json.get("sourcesDigest"), "sourcesDigest"),
                Collections.unmodifiableSortedMap(classes),
                Collections.unmodifiableSortedSet(new TreeSet<>(edges)),
                Collections.unmodifiableSortedMap(tests),
                undecided,
                sorted(json.get("declaredFiles"), "declaredFiles"),
                stringMap(json.get("unanalyzableFiles"), "unanalyzableFiles"),
                stringMap(json.get("unknownUsers"), "unknownUsers"));
    }

    private static void members(Map<String, Object> json, Set<String> expected, String name) {
        if (!json.keySet().equals(expected)) {
            throw new JsonException("Expected the members " + new TreeSet<>(expected) + " in '" + name + "', found "
                    + json.keySet());
        }
    }

    private static void nonEmpty(boolean empty, String name) {
        if (empty) {
            throw new JsonException("Unexpected empty value for '" + name + "'");
        }
    }

    private static String nullableString(Object value, String name) {
        return value == null ? null : CanonicalJson.string(value, name);
    }

    private static SortedSet<String> sorted(Object value, String name) {
        SortedSet<String> result = new TreeSet<>();
        for (String item : CanonicalJson.strings(value, name)) {
            if (!result.isEmpty() && result.last().compareTo(item) >= 0) {
                throw new JsonException("Unsorted or duplicate item '" + item + "' in '" + name + "'");
            }
            result.add(item);
        }
        return Collections.unmodifiableSortedSet(result);
    }

    private static SortedMap<String, String> stringMap(Object value, String name) {
        SortedMap<String, String> result = new TreeMap<>();
        CanonicalJson.object(value, name)
                .forEach((key, item) -> result.put(key, CanonicalJson.string(item, name + "." + key)));
        return Collections.unmodifiableSortedMap(result);
    }
}
