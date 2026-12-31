package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.gradle.TestLinks;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadDirectoriesTest {

    @TempDir
    Path directory;

    private final TestLinks links = new TestLinks();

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

    /** Another project creates its build directory just before the check for a broken link. */
    @Test
    void aTaskCreatesAnOutputWhileAnotherLooksAtItsInputs() throws IOException {
        Path build = directory.resolve("tools/build");
        Path classes = build.resolve("classes/java/main");
        Path result = Place.real(classes, path -> {
            try {
                return path.toRealPath();
            } catch (NoSuchFileException missing) {
                if (path.equals(build)) {
                    Files.createDirectories(build);
                }
                throw missing;
            }
        });
        assertEquals(build.toRealPath().resolve("classes/java/main"), result);
    }

    @Test
    void aPathThatStillCannotBeResolvedCountsAsUnknown() throws IOException {
        Path build = Files.createDirectory(directory.resolve("build"));
        assertThrows(NoSuchFileException.class, () -> Place.real(build, path -> {
            throw new NoSuchFileException(path.toString());
        }));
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

    private void link(String link, String target) throws Exception {
        links.add(directory.resolve(link), directory.resolve(target));
    }

    @AfterEach
    void removeLinks() throws IOException {
        links.close();
    }

    /** A skipped task left the directory, and a class path names the link, or the other way round. */
    @Test
    void leftoversAreFoundThroughLinks() throws Exception {
        Files.createDirectories(directory.resolve("tools"));
        Files.writeString(directory.resolve("tools/Word.class"), "");
        link("alias", "tools");
        assertEquals(path("alias/Word.class"),
                CurrentBuild.leftover(List.of(path("tools")), Set.of(new File(path("alias/Word.class")))));
        assertEquals(path("tools"), CurrentBuild.leftover(List.of(path("alias")), Set.of(new File(path("tools")))));
        assertNull(CurrentBuild.leftover(List.of(path("alias")), Set.of(new File(path("tools/Gone.class")))));
        assertNull(CurrentBuild.leftover(List.of(path("alias")), Set.of(new File(path("docs")))));

        // A directory of the class path that has a link to a package.
        Files.createDirectories(directory.resolve("tools/words"));
        Files.createDirectories(directory.resolve("bundle/inner"));
        assertNull(CurrentBuild.leftover(List.of(path("tools")), Set.of(new File(path("bundle")))));
        link("bundle/inner/words", "tools/words");
        assertEquals(directory.toRealPath().resolve("bundle/inner/words").toString(),
                CurrentBuild.leftover(List.of(path("tools")), Set.of(new File(path("bundle")))));
    }

    @Test
    void everyDirectoryIsReadIfTheInputsAreNotKnown() {
        assertEquals(Set.of(path("tools"), path("docs")),
                ReadDirectories.among(List.of(path("tools"), path("docs")), () -> {
                    throw new IllegalStateException("not known yet");
                }));
    }
}
