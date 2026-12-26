package com.triumphinteractive.testgate.core.graph;

import static com.triumphinteractive.testgate.core.selection.GraphFixture.classInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.JsonException;
import java.io.IOException;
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
            new TreeMap<>(Map.of("c", "other reason")));

    @Test
    void undecidedTestsMustBeTests() {
        assertThrows(JsonException.class, () -> GraphJson.parse(
                GraphJson.write(GRAPH).replaceFirst("(\"undecidedTests\": \\[\\s*)\"p.A\"", "$1\"p.B\"")));
    }

    @TempDir
    Path directory;

    @Test
    void readsWhatItWrote() throws IOException {
        Path file = directory.resolve("graph.json");
        GraphJson.writeFile(file, GRAPH);
        assertEquals(GRAPH, GraphJson.readFile(file));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "\"schemaVersion\": 2 | \"schemaVersion\": 1",
        "\"schemaVersion\": 2 | \"schemaVersion\": \"1\"",
        "\"commitSha\": null, | ",
        "\"commitSha\": null | \"commitSha\": null, \"extra\": 1",
        "\"sourcesDigest\": \"d\" | \"sourcesDigest\": null",
        "\"interfaceType\": false, | ",
        "\"testClass\": true | \"testClass\": \"true\"",
        "\"shapeDigest\": \"s\" | \"shapeDigest\": null",
        "\"p/X\" | \"p/Z\"",
        "\"p/X\" | \"p/Y\"",
        "\"f()V\": \"m\" | \"f()V\": 1",
        "\"b\": \"reason\" | \"b\": null"})
    void anythingUnexpectedIsRejected(String part, String replacement) {
        String text = GraphJson.write(GRAPH);
        assertTrue(text.contains(part), part);
        String changed = text.replace(part, replacement == null ? "" : replacement);
        assertThrows(JsonException.class, () -> GraphJson.parse(changed));
    }
}
