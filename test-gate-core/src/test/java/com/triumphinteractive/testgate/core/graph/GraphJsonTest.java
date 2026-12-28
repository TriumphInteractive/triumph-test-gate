package com.triumphinteractive.testgate.core.graph;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.classInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.GraphFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GraphJsonTest {

    private static final DependencyGraph GRAPH = new DependencyGraph(
            null,
            "d",
            new TreeMap<>(Map.of("p/A", classInfo("p/A", null, "s", new TreeMap<>(Map.of("f()V", "m")),
                    new TreeSet<>(List.of("java/lang/Object")), new TreeSet<>(List.of("p/X", "p/Y")), false, true))),
            new TreeSet<>(List.of(new Edge("test:p.A", "class:p/A", "test"), new Edge("class:p/A", "file:a", "k"))),
            new TreeMap<>(Map.of(":test", new TreeSet<>(List.of("p.A")), ":other", new TreeSet<>())),
            new TreeSet<>(List.of("p.A")),
            new TreeSet<>(List.of("a")),
            new TreeMap<>(Map.of("b", "reason")),
            new TreeMap<>(Map.of("c", "other reason")),
            new TreeSet<>(List.of("find", "save")));

    @Test
    void undecidedTestsMustBeTests() {
        assertThrows(JsonException.class, () -> GraphJson.parse(
                GraphJson.write(GRAPH).replaceFirst("(\"undecidedTests\":\\[)\"p.A\"", "$1\"p.B\"")));
    }

    @TempDir
    Path directory;

    @Test
    void repeatedMethodBodiesStayCompactAndDifferentBodiesSurvive() throws IOException {
        GraphFixture fixture = new GraphFixture();
        String common = Digests.sha256("common");
        for (int i = 0; i < 128; i++) {
            String name = "p/Example$_closure" + i;
            fixture.production(name, "first()V=" + common, "second()V=" + common,
                    "third()V=" + common, "run()V=" + Digests.sha256(name));
            fixture.uses(name, "p/Helper");
        }
        DependencyGraph graph = fixture.data("commit");
        Path file = directory.resolve("graph.json");
        GraphJson.writeFile(file, graph);
        assertEquals(graph, GraphJson.readFile(file));
        String text = Files.readString(file);
        assertEquals(GraphJson.write(graph), text);
        assertEquals(1, text.lines().count(), "characters: " + text.length());
        assertTrue(text.length() < 128 * 500, "characters: " + text.length());
        assertEquals(text.indexOf(common), text.lastIndexOf(common));
        assertTrue(text.contains(common));
        assertThrows(JsonException.class, () -> GraphJson.parse(text.replace("\"first()V\":0", "\"first()V\":1")));
    }

    @Test
    void oldVersionIsRejectedBeforeItsClassFieldsAreInterpreted() {
        String old = "{\"classes\":{\"p/A\":{\"obsolete\":true}},\"edges\":{},\"schemaVersion\":3}";
        assertEquals("Unsupported schemaVersion 3 of the graph, this version of the gate reads 5.",
                assertThrows(JsonException.class, () -> GraphJson.parse(old)).getMessage());
    }

    @Test
    void digestIsOfTheExactUtf8BytesAndInvalidInputIsRejected() throws IOException {
        Path file = directory.resolve("graph.json");
        DependencyGraph graph = GRAPH.withSourcesDigest("a\n\"\\\u0001\u00e9\ud83d\ude42");
        assertEquals(Digests.sha256(GraphJson.write(graph)), GraphJson.writeAndDigest(file, graph));
        assertEquals(GraphJson.write(graph), Files.readString(file));
        assertEquals(graph, GraphJson.readFile(file));
        Files.write(file, new byte[] { (byte) 0xff });
        assertThrows(JsonException.class, () -> GraphJson.readFile(file));
    }

    @Test
    void pairedTypeAndDispatchTargetsAreWrittenOnceAndRestoredExactly() {
        GraphFixture fixture = new GraphFixture();
        fixture.edge("class:A", "class:Service", EdgeKinds.TYPE)
                .edge("class:A", "dispatch:Service", EdgeKinds.DISPATCH)
                .edge("class:B", "class:Service", EdgeKinds.TYPE)
                .edge("class:C", "dispatch:Other", EdgeKinds.DISPATCH)
                .edge("class:C", "file:x", "+");
        String text = GraphJson.write(fixture.data(null));
        assertEquals(fixture.data(null), GraphJson.parse(text));
        assertTrue(!text.contains("dispatch:Service"));
    }

    @Test
    void readsWhatItWrote() throws IOException {
        Path file = directory.resolve("graph.json");
        GraphJson.writeFile(file, GRAPH);
        assertEquals(GRAPH, GraphJson.readFile(file));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "\"schemaVersion\":5 | \"schemaVersion\":1",
        "\"schemaVersion\":5 | \"schemaVersion\":\"1\"",
        "\"commitSha\":null, | ",
        "\"commitSha\":null | \"commitSha\":null,\"extra\":1",
        "\"sourcesDigest\":\"d\" | \"sourcesDigest\":null",
        "\"interfaceType\":false, | ",
        "\"testClass\":true | \"testClass\":\"true\"",
        "\"shapeDigest\":\"s\" | \"shapeDigest\":null",
        "\"p/X\" | \"p/Z\"",
        "\"p/X\" | \"p/Y\"",
        "\"f()V\":\"m\" | \"f()V\":1",
        "\"f()V\":\"m\" | \"f()V\":\"m\",\"f()V\":\"m\"",
        "\"b\":\"reason\" | \"b\":null",
        "\"file:a\" | \"file:a\",\"file:a\"",
        "\"file:a\" | ",
        "\"unknownUsers\":{\"c\":\"other reason\"} | \"unknownUsers\":{} } } {} {}"})
    void anythingUnexpectedIsRejected(String part, String replacement) {
        String text = GraphJson.write(GRAPH);
        assertTrue(text.contains(part), part);
        String changed = text.replace(part, replacement == null ? "" : replacement);
        assertThrows(JsonException.class, () -> GraphJson.parse(changed));
    }
}
