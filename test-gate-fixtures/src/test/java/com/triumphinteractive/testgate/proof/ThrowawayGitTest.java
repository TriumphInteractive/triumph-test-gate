package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ThrowawayGitTest {

    @TempDir
    private Path directory;

    @Test
    void repositoryHasNothingOfTheUserAndTheHeadComesFromItsFiles() throws Exception {
        Path repository = directory.resolve("repository");
        ThrowawayGit.init(repository);
        assertEquals("main", ThrowawayGit.run(repository, "symbolic-ref", "--short", "HEAD").strip());
        assertFalse(Files.exists(repository.resolve(".git/hooks")));
        for (String line : ThrowawayGit.run(repository, "config", "--list", "--show-scope").lines().toList()) {
            assertTrue(line.startsWith("global\t") || line.startsWith("local\t"), line);
        }
        for (String setting : List.of("core.hooksPath", "filter.lfs.process", "init.templateDir")) {
            assertEquals("", ThrowawayGit.run(repository, "config", "--default", "", "--get", setting).strip());
        }

        Files.writeString(repository.resolve("a.txt"), "1\n");
        String first = ThrowawayGit.commitAll(repository, "first");
        assertEquals(ThrowawayGit.run(repository, "rev-parse", "HEAD").strip(), first);
        assertEquals("a.txt", ThrowawayGit.run(repository, "ls-tree", "--name-only", "HEAD").strip());

        // A second call leaves the repository alone.
        ThrowawayGit.init(repository);
        assertEquals(first, ThrowawayGit.head(repository));
        // Packed references, a detached commit, and a linked working tree.
        ThrowawayGit.run(repository, "pack-refs", "--all");
        assertEquals(first, ThrowawayGit.head(repository));
        ThrowawayGit.run(repository, "checkout", "-q", "--detach");
        assertEquals(first, ThrowawayGit.head(repository));
        Path linked = directory.resolve("linked");
        ThrowawayGit.run(repository, "worktree", "add", "-q", linked.toString(), "main");
        assertEquals(first, ThrowawayGit.head(linked));
    }
}
