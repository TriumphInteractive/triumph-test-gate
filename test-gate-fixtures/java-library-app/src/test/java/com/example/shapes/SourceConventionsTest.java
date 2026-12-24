package com.example.shapes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Reads source files instead of using the classes: no bytecode shows what this test depends on. */
class SourceConventionsTest {

    @Test
    void shapesDoNotDependOnExporters() throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.list(Path.of("src/main/java/com/example/shapes"))) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        assertFalse(sources.isEmpty());
        for (Path source : sources) {
            assertEquals(0, Files.readAllLines(source).stream()
                    .filter(line -> line.startsWith("import com.example.shapes.export")).count(), source.toString());
        }
    }

    @Test
    void nobodyPrintsToTheConsole() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path source : files.filter(Files::isRegularFile).toList()) {
                assertFalse(Files.readString(source).contains("System.out"), source.toString());
            }
        }
    }
}
