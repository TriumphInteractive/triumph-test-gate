package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadDirectoriesTest {

    @TempDir
    Path directory;

    private String path(String name) {
        return directory.resolve(name).toFile().getAbsolutePath();
    }

    private Set<String> among(String... inputs) {
        return ReadDirectories.among(List.of(path("tools"), path("docs")),
                List.of(inputs).stream().map(input -> new File(path(input))).toList());
    }

    @Test
    void aDirectoryIsReadIfAnInputIsInItOrContainsIt() {
        assertEquals(Set.of(), among());
        assertEquals(Set.of(path("tools")), among("tools/src/Word.java"));
        assertEquals(Set.of(path("docs")), among("docs"));
        assertEquals(Set.of(path("tools"), path("docs")), among("app/One.java", ""));
        // The name of another directory can start with the same letters.
        assertEquals(Set.of(), among("tools-of-others/Word.java", "app/tools/Word.java", "doc"));
    }

    @Test
    void everyDirectoryIsReadIfTheInputsAreNotKnown() {
        assertEquals(Set.of(path("tools"), path("docs")),
                ReadDirectories.among(List.of(path("tools"), path("docs")), () -> {
                    throw new IllegalStateException("not known yet");
                }));
    }
}
