package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadDirectoriesTest {

    @TempDir
    Path directory;

    private final List<Path> links = new ArrayList<>();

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
        // One that is not there is read where it would be.
        assertEquals(Set.of(path("docs")), among("docs/gone/Word.java"));
        // The name of another directory can start with the same letters.
        assertEquals(Set.of(), among("tools-of-others/Word.java", "app/tools/Word.java", "doc"));
    }

    /** Through a link to the directory, through one inside of an input, and with a link in the place of the directory. */
    @Test
    void linksLeadToTheDirectory() throws Exception {
        Files.createDirectories(directory.resolve("tools/src"));
        Files.writeString(directory.resolve("tools/src/Word.java"), "");
        Files.createDirectories(directory.resolve("data/inner"));
        link("alias", "tools");
        link("data/inner/more", "tools/src");
        assertEquals(Set.of(path("tools")), among("alias/src/Word.java"));
        assertEquals(Set.of(path("tools")), among("data"));
        assertEquals(Set.of(path("alias")), ReadDirectories.among(List.of(path("alias")),
                List.of(new File(path("tools/src/Word.java")))));
        // A circle must end.
        link("data/inner/again", "data");
        assertEquals(Set.of(path("tools")), among("data"));
    }

    @Test
    void anotherCaseIsTheSameDirectoryWhereTheFileSystemSaysSo() throws Exception {
        Files.createDirectories(directory.resolve("tools"));
        Files.writeString(directory.resolve("tools/Word.java"), "");
        assumeTrue(Files.exists(directory.resolve("TOOLS/word.java")));
        assertEquals(Set.of(path("tools")), among("TOOLS/word.java"));
    }

    /** A junction on Windows, which needs no rights. */
    private void link(String link, String target) throws Exception {
        if (File.separatorChar == '\\') {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", path(link), path(target))
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor(), output);
        } else {
            Files.createSymbolicLink(directory.resolve(link), directory.resolve(target));
        }
        links.add(directory.resolve(link));
    }

    /** Whoever empties the temporary directory must not go through them. */
    @AfterEach
    void removeLinks() throws IOException {
        for (Path link : links) {
            Files.delete(link);
        }
    }

    @Test
    void everyDirectoryIsReadIfTheInputsAreNotKnown() {
        assertEquals(Set.of(path("tools"), path("docs")),
                ReadDirectories.among(List.of(path("tools"), path("docs")), () -> {
                    throw new IllegalStateException("not known yet");
                }));
    }
}
