package com.triumphinteractive.testgate.core.graph;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Compact, ordered graph format. Neither direction constructs a second tree of JSON objects. */
public final class GraphJson {

    private static final JsonFactory JSON = JsonFactory.builder()
            .disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES).build();

    private GraphJson() {
    }

    public static String write(DependencyGraph graph) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            write(bytes, graph);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    public static void writeFile(Path file, DependencyGraph graph) throws IOException {
        writeAndDigest(file, graph);
    }

    /** The receipt needs the digest of the bytes written, even if someone then replaces the file. */
    public static String writeAndDigest(Path file, DependencyGraph graph) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
        try {
            MessageDigest digest = Digests.sha256Digest();
            try (var stream = new DigestOutputStream(Files.newOutputStream(temporary), digest)) {
                write(stream, graph);
            }
            CanonicalJson.replace(temporary, file);
            return HexFormat.of().formatHex(digest.digest());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** The digest that {@link #writeAndDigest} gives, without a file. */
    public static String digest(DependencyGraph graph) throws IOException {
        MessageDigest digest = Digests.sha256Digest();
        try (var stream = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            write(stream, graph);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void write(OutputStream stream, DependencyGraph graph) throws IOException {
        try (JsonGenerator out = JSON.createGenerator(stream)) {
            out.writeStartObject();
            out.writeNumberField("schemaVersion", DependencyGraph.SCHEMA_VERSION);
            out.writeStringField("sourcesDigest", graph.sourcesDigest());
            out.writeObjectFieldStart("structure");
            Map<String, Integer> bodies = sharedBodies(graph);
            strings(out, "bodies", bodies.keySet());
            strings(out, "calledNames", graph.calledNames());
            out.writeObjectFieldStart("classes");
            for (var entry : graph.classes().entrySet()) {
                ClassInfo info = entry.getValue();
                if (!entry.getKey().equals(info.name())) {
                    throw new IllegalArgumentException("Class " + info.name() + " is stored as " + entry.getKey());
                }
                out.writeObjectFieldStart(info.name());
                out.writeBooleanField("abstractType", info.abstractType());
                strings(out, "annotations", info.annotations());
                out.writeStringField("concreteShapeDigest", info.concreteShapeDigest());
                strings(out, "fields", info.fields());
                out.writeBooleanField("interfaceType", info.interfaceType());
                out.writeStringField("memberDigest", info.memberDigest());
                out.writeObjectFieldStart("methodDigests");
                for (var method : info.methodDigests().entrySet()) {
                    Integer index = bodies.get(method.getValue());
                    if (index == null) {
                        out.writeStringField(method.getKey(), method.getValue());
                    } else {
                        out.writeNumberField(method.getKey(), index);
                    }
                }
                out.writeEndObject();
                out.writeStringField("shapeDigest", info.shapeDigest());
                out.writeStringField("sourceFile", info.sourceFile());
                strings(out, "spockFeatures", info.spockFeatures());
                strings(out, "supertypes", info.supertypes());
                out.writeBooleanField("testClass", info.testClass());
                out.writeEndObject();
            }
            out.writeEndObject();
            out.writeStringField("commitSha", graph.commitSha());
            strings(out, "declaredFiles", graph.declaredFiles());
            out.writeObjectFieldStart("edges");
            // Edges arrive sorted by source, target, kind. Group only one source at a time.
            String source = null;
            Map<String, List<String>> kinds = new TreeMap<>();
            for (Edge edge : graph.edges()) {
                if (!edge.source().equals(source)) {
                    if (source != null) {
                        edgeGroups(out, source, kinds);
                        kinds.clear();
                    }
                    source = edge.source();
                }
                String kind = edge.kind().startsWith("+") ? "+" + edge.kind() : edge.kind();
                kinds.computeIfAbsent(kind, unused -> new ArrayList<>()).add(edge.target());
            }
            if (source != null) {
                edgeGroups(out, source, kinds);
            }
            out.writeEndObject();
            groups(out, "tests", graph.tests());
            stringMap(out, "unanalyzableFiles", graph.unanalyzableFiles());
            strings(out, "undecidedTests", graph.undecidedTests());
            stringMap(out, "unknownUsers", graph.unknownUsers());
            out.writeEndObject();
            out.writeEndObject();
            out.writeRaw('\n');
        }
    }

    /** Keep unique digests inline. The index of a repeated one is its position in lexical order. */
    private static Map<String, Integer> sharedBodies(DependencyGraph graph) {
        Set<String> seen = new HashSet<>();
        Map<String, Integer> repeated = new TreeMap<>();
        for (ClassInfo info : graph.classes().values()) {
            for (String digest : info.methodDigests().values()) {
                if (!seen.add(digest)) {
                    repeated.put(digest, 0);
                }
            }
        }
        int index = 0;
        for (var entry : repeated.entrySet()) {
            entry.setValue(index++);
        }
        return repeated;
    }

    /** The builder emits the same targets twice. Only fold exact pairs, including for contributor edges. */
    private static void edgeGroups(JsonGenerator out, String source, Map<String, List<String>> kinds)
            throws IOException {
        List<String> types = kinds.get(EdgeKinds.TYPE);
        List<String> dispatch = kinds.get(EdgeKinds.DISPATCH);
        if (types != null && dispatch != null && types.size() == dispatch.size()) {
            boolean paired = true;
            for (int i = 0; i < types.size(); i++) {
                String type = types.get(i);
                if (!type.startsWith(NodeIds.CLASS)
                        || !dispatch.get(i).equals(NodeIds.DISPATCH + type.substring(NodeIds.CLASS.length()))) {
                    paired = false;
                    break;
                }
            }
            if (paired) {
                kinds.remove(EdgeKinds.TYPE);
                kinds.remove(EdgeKinds.DISPATCH);
                kinds.put("+", types);
            }
        }
        groups(out, source, kinds);
    }

    private static void groups(JsonGenerator out, String key, Map<String, ? extends Iterable<String>> groups)
            throws IOException {
        out.writeObjectFieldStart(key);
        for (var entry : groups.entrySet()) {
            strings(out, entry.getKey(), entry.getValue());
        }
        out.writeEndObject();
    }

    private static void strings(JsonGenerator out, String key, Iterable<String> values) throws IOException {
        out.writeArrayFieldStart(key);
        for (String value : values) {
            out.writeString(value);
        }
        out.writeEndArray();
    }

    private static void stringMap(JsonGenerator out, String key, Map<String, String> values) throws IOException {
        out.writeObjectFieldStart(key);
        for (var entry : values.entrySet()) {
            out.writeStringField(entry.getKey(), entry.getValue());
        }
        out.writeEndObject();
    }

    public static DependencyGraph parse(String text) {
        try {
            return read(new StringReader(text));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static DependencyGraph readFile(Path file) throws IOException {
        return read(Files.newBufferedReader(file));
    }

    /** Consumes and closes a strict UTF-8 reader, either of the file or of the snapshot bound to a receipt. */
    public static DependencyGraph read(Reader reader) throws IOException {
        try (reader; JsonParser parser = JSON.createParser(reader)) {
            return new Input(parser).graph();
        } catch (JsonProcessingException | CharacterCodingException e) {
            throw new JsonException("Invalid graph: " + e.getMessage());
        }
    }

    private record Input(JsonParser in) {

        DependencyGraph graph() throws IOException {
            expect(JsonToken.START_OBJECT);
            version();
            field("sourcesDigest");
            String sources = string();
            field("structure");
            expect(JsonToken.START_OBJECT);
            field("bodies");
            List<String> bodies = List.copyOf(strings());
            field("calledNames");
            SortedSet<String> called = strings();
            field("classes");
            SortedMap<String, ClassInfo> classes = new TreeMap<>();
            expect(JsonToken.START_OBJECT);
            for (String name = key(null); name != null; name = key(name)) {
                classes.put(name, type(name, bodies));
            }
            field("commitSha");
            String commit = nullableString();
            field("declaredFiles");
            SortedSet<String> declared = strings();
            field("edges");
            SortedSet<Edge> edges = edges();
            field("tests");
            SortedMap<String, SortedSet<String>> tests = new TreeMap<>();
            expect(JsonToken.START_OBJECT);
            for (String task = key(null); task != null; task = key(task)) {
                tests.put(task, strings());
            }
            field("unanalyzableFiles");
            SortedMap<String, String> unanalyzable = stringMap(null);
            field("undecidedTests");
            SortedSet<String> undecided = strings();
            for (String test : undecided) {
                if (tests.values().stream().noneMatch(names -> names.contains(test))) {
                    throw new JsonException("'undecidedTests' has '" + test + "', which 'tests' does not have");
                }
            }
            field("unknownUsers");
            SortedMap<String, String> unknown = stringMap(null);
            expect(JsonToken.END_OBJECT);
            expect(JsonToken.END_OBJECT);
            expect(null);
            return new DependencyGraph(commit, sources, Collections.unmodifiableSortedMap(classes), edges,
                    Collections.unmodifiableSortedMap(tests), undecided, declared, unanalyzable, unknown,
                    called);
        }

        private void version() throws IOException {
            String first = key(null);
            // Earlier graphs began with classes. Skip their contents only to give the version diagnostic.
            String name = first;
            while (name != null && !name.equals("schemaVersion")) {
                in.nextToken();
                in.skipChildren();
                name = key(name);
            }
            expect(JsonToken.VALUE_NUMBER_INT);
            long version = in.getLongValue();
            if (version != DependencyGraph.SCHEMA_VERSION) {
                throw new JsonException("Unsupported schemaVersion " + version
                        + " of the graph, this version of the gate reads " + DependencyGraph.SCHEMA_VERSION + ".");
            }
            if (!"schemaVersion".equals(first)) {
                throw new JsonException("Expected schemaVersion first in the graph");
            }
        }

        private ClassInfo type(String name, List<String> bodies) throws IOException {
            expect(JsonToken.START_OBJECT);
            field("abstractType");
            boolean abstractType = bool();
            field("annotations");
            SortedSet<String> annotations = strings();
            field("concreteShapeDigest");
            String concrete = nullableString();
            field("fields");
            SortedSet<String> fields = strings();
            field("interfaceType");
            boolean interfaceType = bool();
            field("memberDigest");
            String members = nullableString();
            field("methodDigests");
            SortedMap<String, String> methods = stringMap(bodies);
            field("shapeDigest");
            String shape = string();
            field("sourceFile");
            String source = nullableString();
            field("spockFeatures");
            SortedSet<String> features = strings();
            field("supertypes");
            SortedSet<String> supertypes = strings();
            field("testClass");
            boolean test = bool();
            expect(JsonToken.END_OBJECT);
            return new ClassInfo(name, source, shape, methods, supertypes, annotations, interfaceType, test,
                    abstractType, features, concrete, fields, members);
        }

        private SortedSet<Edge> edges() throws IOException {
            SortedSet<Edge> edges = new TreeSet<>();
            expect(JsonToken.START_OBJECT);
            for (String source = key(null); source != null; source = key(source)) {
                expect(JsonToken.START_OBJECT);
                String kind = key(null);
                if (kind == null) {
                    throw new JsonException("No edges for " + source);
                }
                do {
                    if (kind.startsWith("+") && !kind.equals("+") && !kind.startsWith("++")) {
                        throw new JsonException("Invalid edge kind " + kind);
                    }
                    expect(JsonToken.START_ARRAY);
                    String previous = null;
                    while (in.nextToken() != JsonToken.END_ARRAY) {
                        String target = ordered(previous, currentString());
                        if (kind.equals("+")) {
                            if (!target.startsWith(NodeIds.CLASS)) {
                                throw new JsonException("Expected a paired class target");
                            }
                            add(edges, new Edge(source, target, EdgeKinds.TYPE));
                            add(edges, new Edge(source, NodeIds.DISPATCH + target.substring(NodeIds.CLASS.length()),
                                    EdgeKinds.DISPATCH));
                        } else {
                            add(edges, new Edge(source, target, kind.startsWith("++") ? kind.substring(1) : kind));
                        }
                        previous = target;
                    }
                    if (previous == null) {
                        throw new JsonException("No targets for " + source + "." + kind);
                    }
                    kind = key(kind);
                } while (kind != null);
            }
            return Collections.unmodifiableSortedSet(edges);
        }

        private static void add(Set<Edge> edges, Edge edge) {
            if (!edges.add(edge)) {
                throw new JsonException("Duplicate edge " + edge);
            }
        }

        private SortedMap<String, String> stringMap(List<String> bodies) throws IOException {
            SortedMap<String, String> values = new TreeMap<>();
            expect(JsonToken.START_OBJECT);
            for (String key = key(null); key != null; key = key(key)) {
                if (in.nextToken() == JsonToken.VALUE_NUMBER_INT && bodies != null) {
                    int index = in.getIntValue();
                    if (index < 0 || index >= bodies.size()) {
                        throw new JsonException("Unknown method digest " + index);
                    }
                    values.put(key, bodies.get(index));
                } else {
                    values.put(key, currentString());
                }
            }
            return Collections.unmodifiableSortedMap(values);
        }

        private SortedSet<String> strings() throws IOException {
            SortedSet<String> values = new TreeSet<>();
            expect(JsonToken.START_ARRAY);
            String previous = null;
            while (in.nextToken() != JsonToken.END_ARRAY) {
                previous = ordered(previous, currentString());
                values.add(previous);
            }
            return Collections.unmodifiableSortedSet(values);
        }

        private String key(String previous) throws IOException {
            if (in.nextToken() == JsonToken.END_OBJECT) {
                return null;
            }
            if (!in.hasToken(JsonToken.FIELD_NAME)) {
                throw new JsonException("Expected a graph member");
            }
            return ordered(previous, in.currentName());
        }

        private static String ordered(String previous, String value) {
            if (previous != null && previous.compareTo(value) >= 0) {
                throw new JsonException("Unsorted or duplicate graph entry: " + value);
            }
            return value;
        }

        private void field(String name) throws IOException {
            if (!name.equals(in.nextFieldName())) {
                throw new JsonException("Expected graph member " + name);
            }
        }

        private boolean bool() throws IOException {
            JsonToken token = in.nextToken();
            if (token != JsonToken.VALUE_TRUE && token != JsonToken.VALUE_FALSE) {
                throw new JsonException("Expected a boolean for " + in.currentName());
            }
            return token == JsonToken.VALUE_TRUE;
        }

        private String nullableString() throws IOException {
            return in.nextToken() == JsonToken.VALUE_NULL ? null : currentString();
        }

        private String string() throws IOException {
            expect(JsonToken.VALUE_STRING);
            return in.getText();
        }

        private String currentString() throws IOException {
            if (!in.hasToken(JsonToken.VALUE_STRING)) {
                throw new JsonException("Expected a string for " + in.currentName());
            }
            return in.getText();
        }

        private void expect(JsonToken expected) throws IOException {
            if (in.nextToken() != expected) {
                throw new JsonException("Expected " + expected + " in graph, found " + in.currentToken());
            }
        }
    }
}
