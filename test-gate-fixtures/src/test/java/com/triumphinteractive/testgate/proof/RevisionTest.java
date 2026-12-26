package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RevisionTest {

    @TempDir
    Path directory;

    @Test
    void namesTheCommitAndWhetherSomethingIsNotInIt() throws Exception {
        git("init", "-q");
        Files.writeString(directory.resolve("a.txt"), "a\n");
        git("add", "-A");
        git("commit", "-q", "-m", "First");

        Revision clean = Revision.of(directory);
        assertTrue(clean.commit().matches("[0-9a-f]{40}"), clean.commit());
        assertFalse(clean.dirty());
        assertEquals(clean.commit(), clean.toString());

        Path added = Files.writeString(directory.resolve("b.txt"), "b\n");
        assertEquals(new Revision(clean.commit(), true), Revision.of(directory), "a new file");
        Files.delete(added);
        Files.writeString(directory.resolve("a.txt"), "changed\n");
        Revision changed = Revision.of(directory);
        assertEquals(new Revision(clean.commit(), true), changed);
        assertEquals(clean.commit() + " with changes that are not in it", changed.toString());

        Map<String, Object> document = new TreeMap<>();
        changed.addTo(document);
        assertEquals(Map.of("gitRevision", clean.commit(), "gitDirty", true), document);
    }

    /** A proof whose result cannot say what it ran on must not start. */
    @Test
    void aDirectoryWithoutACommitIsAnError() throws Exception {
        git("init", "-q");
        assertThrows(IllegalStateException.class, () -> Revision.of(directory));
    }

    private void git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=test", "-c",
                "user.email=test@example.com", "-c", "commit.gpgsign=false", "-c", "core.autocrlf=false"));
        command.addAll(List.of(arguments));
        assertEquals(0, new ProcessBuilder(command).directory(directory.toFile()).inheritIO().start().waitFor());
    }
}
