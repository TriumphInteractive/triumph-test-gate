package com.triumphinteractive.testgate.core.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CanonicalJsonTest {

    @Test
    void keyOrderDoesNotDependOnInsertionOrder() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("b", List.of(1, "x\n\"\\\u0001"));
        value.put("a", null);
        assertEquals("{\n  \"a\": null,\n  \"b\": [\n    1,\n    \"x\\n\\\"\\\\\\u0001\"\n  ]\n}\n",
                CanonicalJson.write(value));
    }

    @Test
    void parsedDocumentsWriteBackToTheSameBytes() {
        String text = CanonicalJson.write(Map.of("list", List.of(Map.of(), List.of(), true, -7L), "s", "\u00e9\ud83d\ude00"));
        assertEquals(text, CanonicalJson.write(CanonicalJson.parse(text)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{\"a\":1,\"a\":2}", "1.5", "01", "[1,]", "{} x", "\"\\u00g0\"", "tru", "99999999999999999999"})
    void malformedDocumentsAreRejected(String text) {
        assertThrows(JsonException.class, () -> CanonicalJson.parse(text));
    }

    @Test
    void fileIsWrittenOverAnExistingOneAndLeavesNothingBehind(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("nested/document.json");
        CanonicalJson.writeFile(file, Map.of("a", 1));
        CanonicalJson.writeFile(file, Map.of("a", 2));
        assertEquals(Map.of("a", 2L), CanonicalJson.readFile(file));
        try (var files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList());
        }
    }
}
