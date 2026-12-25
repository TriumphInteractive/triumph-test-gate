package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRepositoryTest {

    @TempDir
    Path temp;

    private TemporaryRepository repo;
    private String base;
    private final String marker = "marker-" + UUID.randomUUID() + ".txt";

    @BeforeEach
    void createRepository() throws Exception {
        repo = new TemporaryRepository(temp.resolve("repo"));
        repo.write(".gitignore", "build/\n*.local\n");
        repo.write("src/a.txt", "a\n");
        repo.write("src/b.txt", "content of b that is long enough to be found as a rename\n");
        repo.write("src/c.txt", "c\n");
        base = repo.commit();
    }

    private Map<String, Status> changes() {
        return statuses(state(repo.root, base));
    }

    /** @param files what the caller found on disk */
    static GitRepository.State state(Path root, String base, String... files) {
        try {
            return GitRepository.open(root).capture(base, List.of(files));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What differs from the base commit. */
    static Map<String, Status> statuses(GitRepository.State state) {
        Map<String, Status> result = new TreeMap<>();
        state.sinceBase().forEach((path, change) -> result.put(path, change.status()));
        return result;
    }

    @Test
    void combinesCommittedStagedUnstagedAndUntrackedChanges() throws Exception {
        assertEquals(Map.of(), changes());
        repo.write("src/a.txt", "committed\n");
        repo.write("src/new.txt", "new\n");
        repo.commit();
        repo.write("src/staged.txt", "staged\n");
        repo.git("add", "src/staged.txt");
        repo.write("src/c.txt", "unstaged\n");
        repo.write("untracked.txt", "x\n");
        repo.write("build/out.txt", "ignored\n");
        assertEquals(Map.of("src/a.txt", Status.MODIFIED, "src/new.txt", Status.ADDED, "src/staged.txt", Status.ADDED,
                "src/c.txt", Status.MODIFIED, "untracked.txt", Status.ADDED), changes());
    }

    @Test
    void renameIsDeletionAndAddition() throws Exception {
        repo.git("config", "diff.renames", "copies");
        repo.git("mv", "src/b.txt", "src/moved.txt");
        repo.commit();
        assertEquals(Map.of("src/b.txt", Status.DELETED, "src/moved.txt", Status.ADDED), changes());
    }

    @Test
    void caseOnlyRenameIsDeletionAndAddition() throws Exception {
        repo.git("mv", "src/b.txt", "src/B.txt");
        repo.commit();
        assertEquals(Map.of("src/b.txt", Status.DELETED, "src/B.txt", Status.ADDED), changes());
    }

    @Test
    void revertedChangeIsNoChange() throws Exception {
        repo.write("src/a.txt", "x\n");
        repo.commit();
        repo.write("src/a.txt", "a\n");
        assertEquals(Map.of(), changes());
    }

    @Test
    void indexFlagsDoNotHideEdits() throws Exception {
        repo.git("update-index", "--assume-unchanged", "src/a.txt");
        repo.git("update-index", "--skip-worktree", "src/c.txt");
        repo.write("src/a.txt", "hidden\n");
        repo.write("src/c.txt", "hidden\n");
        assertEquals("", repo.git("status", "--porcelain"));
        assertEquals(Map.of("src/a.txt", Status.MODIFIED, "src/c.txt", Status.MODIFIED), changes());
    }

    @Test
    void editThatKeepsSizeAndTimeIsFound() throws Exception {
        Path file = repo.root.resolve("src/a.txt");
        FileTime committed = Files.getLastModifiedTime(file);
        repo.git("status");
        Files.writeString(file, "b\n");
        Files.setLastModifiedTime(file, committed);
        // The index of the user trusts size and time on Windows and does not see this edit. On Linux, Git also compares
        // the time of the change of the inode, so nothing can be asserted about its own answer here.
        assertEquals(Map.of("src/a.txt", Status.MODIFIED), changes());
    }

    @Test
    void submoduleCommitAndEditsInsideItAreChanges() throws Exception {
        TemporaryRepository library = new TemporaryRepository(temp.resolve("library"));
        library.write("lib.txt", "1\n");
        library.commit();
        repo.git("submodule", "add", "-q", library.root.toUri().toString(), "lib");
        base = repo.commit();
        assertEquals(Map.of(), changes());

        repo.write("lib/untracked.txt", "x\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        repo.delete("lib/untracked.txt");
        repo.write("lib/lib.txt", "2\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        TemporaryRepository checkout = new TemporaryRepository(repo.root.resolve("lib"));
        checkout.commit();
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
    }

    @Test
    void changedLinkTargetIsFound() throws Exception {
        Path link = repo.root.resolve("src/link.txt");
        try {
            Files.createSymbolicLink(link, Path.of("a.txt"));
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "This user cannot create symbolic links");
        }
        repo.git("config", "core.symlinks", "true");
        base = repo.commit();
        assertEquals(Map.of(), changes());
        Files.delete(link);
        Files.createSymbolicLink(link, Path.of("c.txt"));
        assertEquals(Map.of("src/link.txt", Status.MODIFIED), changes());
        Files.delete(link);
        Files.writeString(link, "a.txt");
        assertEquals(Map.of("src/link.txt", Status.MODIFIED), changes());
    }

    @Test
    void executableFlagIsAChangeWhereTheFileSystemHasIt() throws Exception {
        Path file = repo.root.resolve("src/a.txt");
        assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        repo.git("config", "core.fileMode", "true");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        assertEquals(Map.of("src/a.txt", Status.MODIFIED), changes());
    }

    @Test
    void fileThatBecameADirectoryIsDeletionAndAddition() throws Exception {
        repo.delete("src/a.txt");
        repo.write("src/a.txt/inner.txt", "x\n");
        assertEquals(Map.of("src/a.txt", Status.DELETED, "src/a.txt/inner.txt", Status.ADDED), changes());
    }

    @Test
    void trackedFileThatMatchesGitignoreIsReported() throws Exception {
        repo.write("x.local", "x\n");
        repo.git("add", "-f", "x.local");
        repo.commit();
        assertEquals(Map.of("x.local", Status.ADDED), changes());
    }

    @Test
    void filesThatTheCommitDoesNotContainAreLocal() throws Exception {
        repo.write("src/app.local", "x\n");
        repo.write("build/generated/A.java", "x\n");
        repo.write("src/new.txt", "x\n");
        GitRepository.State state = state(repo.root, base, "src/a.txt", "src/app.local", "build/generated/A.java",
                "src/new.txt", "src/A.txt");
        assertEquals(Map.of("src/new.txt", Status.ADDED), statuses(state),
                "Git says nothing about a file that it ignores");
        assertEquals(Set.of("build/generated/A.java", "src/A.txt", "src/app.local", "src/new.txt"), state.local(),
                "ignored, new, or spelled in another way than in the commit");
        assertEquals(Set.of(), state(repo.root, base).local(), "only the files that the caller names");
    }

    @Test
    void checkoutDigestIsThatOfTheBytesThatGitWrites() throws Exception {
        repo.write("src/two lines.txt", "one\ntwo\n");
        repo.write("src/empty.txt", "");
        repo.write("src/no end.txt", "x");
        repo.write("src/binary.bin", "a\0b\n");
        String commit = repo.commit();
        List<String> paths = List.of("src/a.txt", "src/two lines.txt", "src/empty.txt", "src/no end.txt",
                "src/binary.bin", "src/absent.txt");
        GitRepository git = GitRepository.open(repo.root);
        assertEquals(Map.of("src/a.txt", Digests.sha256("a\n"), "src/two lines.txt", Digests.sha256("one\ntwo\n"),
                "src/empty.txt", Digests.sha256(""), "src/no end.txt", Digests.sha256("x"),
                "src/binary.bin", Digests.sha256("a\0b\n")), git.checkoutDigests(commit, paths));
        assertEquals(Map.of("src/a.txt", Digests.sha256("a\n")), git.checkoutDigests(base, paths),
                "the commit decides, and not the files on disk");

        repo.git("config", "core.autocrlf", "true");
        assertEquals(Map.of("src/a.txt", Digests.sha256("a\r\n"), "src/two lines.txt",
                Digests.sha256("one\r\ntwo\r\n"), "src/empty.txt", Digests.sha256(""), "src/no end.txt",
                Digests.sha256("x"), "src/binary.bin", Digests.sha256("a\0b\n")),
                git.checkoutDigests(commit, paths), "text gets the line endings of this checkout, binary does not");
        repo.git("config", "core.autocrlf", "false");
        repo.write(".gitattributes", "*.txt text eol=crlf\n");
        assertEquals(Digests.sha256("a\r\n"), git.checkoutDigests(commit, paths).get("src/a.txt"),
                "the attributes of the working tree count");
        assertEquals(Map.of(), git.checkoutDigests(commit, List.of()));
    }

    /** Many files are split among several processes of Git; each one gets the digest of its own content. */
    @Test
    void checkoutDigestOfManyFilesIsThatOfEachFile() throws Exception {
        Map<String, String> expected = new TreeMap<>();
        for (int i = 0; i < 1001; i++) {
            String path = "src/many/f" + i + ".txt";
            // Without an end of line, empty, and with several lines.
            String content = "line\n".repeat(i % 4) + (i % 3 == 0 ? "" : "end " + i);
            repo.write(path, content);
            expected.put(path, Digests.sha256(content.replace("\n", "\r\n")));
        }
        String commit = repo.commit();
        repo.git("config", "core.autocrlf", "true");
        assertEquals(expected, new TreeMap<>(GitRepository.open(repo.root).checkoutDigests(commit, expected.keySet())));
    }

    @Test
    void userConfigurationDoesNotChangeTheResult() throws Exception {
        repo.write("caf\u00e9 \"x\".txt".replace("\"", ""), "x\n");
        repo.write("src/a.txt", "changed\n");
        for (String[] setting : new String[][] {{"core.quotepath", "true"}, {"diff.external", "false"},
                {"diff.noprefix", "true"}, {"color.ui", "always"}, {"status.showUntrackedFiles", "no"},
                {"diff.ignoreSubmodules", "all"}, {"diff.autoRefreshIndex", "false"}, {"diff.relative", "true"},
                {"core.pager", "false"}, {"core.safecrlf", "true"}, {"core.fsmonitor", "false"}}) {
            repo.git("config", setting[0], setting[1]);
        }
        assertEquals(Map.of("caf\u00e9 x.txt", Status.ADDED, "src/a.txt", Status.MODIFIED), changes());
    }

    @Test
    void windowsCheckoutIsCleanAndRealLineEndEditIsNot() throws Exception {
        repo.write("src/a.txt", "a\r\n");
        assertEquals(Map.of("src/a.txt", Status.MODIFIED), changes());
        repo.git("config", "core.autocrlf", "true");
        assertEquals(Map.of(), changes());
        assertArrayEquals("a\n".getBytes(StandardCharsets.UTF_8),
                GitRepository.open(repo.root).content(base, "src/a.txt").orElseThrow());
    }

    @Test
    void readsOldContent() throws Exception {
        repo.write("src/a.txt", "changed\n");
        GitRepository git = GitRepository.open(repo.root);
        assertEquals("a\n", new String(git.content(base, "src/a.txt").orElseThrow(), StandardCharsets.UTF_8));
        assertEquals(Optional.empty(), git.content(base, "src/none.txt"));
        assertThrows(GitException.class, () -> git.content("--help", "src/a.txt"));
    }

    @Test
    void shallowCloneDoesNotHaveOldCommits() throws Exception {
        repo.write("src/a.txt", "2\n");
        String head = repo.commit();
        TemporaryRepository other = new TemporaryRepository(temp.resolve("other"));
        other.git("clone", "-q", "--depth", "1", repo.root.toUri().toString(), "clone");
        GitRepository clone = GitRepository.open(other.root.resolve("clone"));
        assertEquals(head, clone.head());
        assertTrue(clone.hasCommit(head));
        assertFalse(clone.hasCommit(base));
        assertFalse(clone.hasCommit("HEAD"));
    }

    @Test
    void worksInLinkedWorktreeAndRejectsSubdirectory() throws Exception {
        Path linked = temp.resolve("linked");
        repo.git("worktree", "add", "-q", linked.toString(), "-b", "other");
        Files.writeString(linked.resolve("src/a.txt"), "linked\n");
        assertEquals(Map.of("src/a.txt", Status.MODIFIED), statuses(state(linked, base)));
        assertThrows(GitException.class, () -> GitRepository.open(repo.root.resolve("src")));
    }

    @Test
    void directoryWithoutRepositoryAndRepositoryWithoutCommitNameTheRepository() throws Exception {
        Path plain = Files.createDirectory(temp.resolve("plain"));
        ConfigurationException none = assertThrows(ConfigurationException.class, () -> GitRepository.open(plain));
        assertEquals("repository", none.option());
        assertTrue(none.getMessage().startsWith(plain + " is not in a Git working tree."), none.getMessage());

        TemporaryRepository unborn = new TemporaryRepository(temp.resolve("unborn"));
        ConfigurationException empty = assertThrows(ConfigurationException.class,
                () -> GitRepository.open(unborn.root).head());
        assertEquals("repository", empty.option());
        assertTrue(empty.getMessage().startsWith(unborn.root + " has no commit that is checked out."),
                empty.getMessage());
    }

    @Test
    void bareRepositoryAndGitDirectoryAreNoWorkingTree() throws Exception {
        Path bare = temp.resolve("bare.git");
        repo.git("clone", "-q", "--bare", repo.root.toUri().toString(), bare.toString());
        for (Path directory : List.of(bare, repo.root.resolve(".git"))) {
            ConfigurationException failure = assertThrows(ConfigurationException.class,
                    () -> GitRepository.open(directory));
            assertEquals("repository", failure.option());
            assertTrue(failure.getMessage().startsWith(directory + " is not in a Git working tree."),
                    failure.getMessage());
        }
    }

    /**
     * Git runs a filter while it compares, which gives a precise moment between the listing of the names and the
     * comparison of the content. The edit there moves the only difference from one file to another: the listing is
     * from before it and knows no new file, the comparison is from after it and finds the old file as in the commit.
     */
    @Test
    void editDuringTheComparisonDoesNotGiveATreeThatNeverExisted() throws Exception {
        interleave("printf added > new.txt && printf 'a\\n' > src/a.txt");
        repo.write("src/a.txt", "edited\n");

        Map<String, Status> found = changes();

        assertEquals("added", Files.readString(repo.root.resolve("new.txt")));
        assertEquals("a\n", Files.readString(repo.root.resolve("src/a.txt")));
        assertEquals(Map.of("new.txt", Status.ADDED), found);
        assertTrue(capture().dirty());
    }

    @Test
    void comparisonFailsIfTheFilesNeverStopChanging() throws Exception {
        repo.write("src/" + marker, "only in this repository\n");
        base = repo.commit();
        AtomicBoolean stop = new AtomicBoolean();
        Thread writer = Thread.ofPlatform().start(() -> {
            for (int i = 0; !stop.get(); i++) {
                try {
                    Files.writeString(repo.root.resolve("extra-" + i + ".txt"), "x");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        });
        GitException failure;
        try {
            failure = assertThrows(GitException.class, this::changes);
        } finally {
            stop.set(true);
            writer.join();
        }
        assertTrue(failure.getMessage().matches("The files of .* changed while the gate compared them with a commit, "
                + "3 times in a row \\(extra-[0-9]+\\.txt changed\\)\\. Run it again when nothing else writes to the "
                + "working tree\\."), failure.getMessage());
        // Other test classes run at the same time and have indexes there too. Ours names the marker file.
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertEquals(List.of(), files.filter(file -> file.getFileName().toString().startsWith("test-gate-git"))
                    .filter(file -> contains(file.resolve("index"), marker)).toList(), "no index is left behind");
        }
    }

    /** Lets Git run {@code edit} each time it reads src/c.txt, after the names of the files were listed. */
    private void interleave(String edit) throws Exception {
        repo.write(".gitattributes", "src/c.txt filter=interleave\n");
        repo.write("src/" + marker, "only in this repository\n");
        base = repo.commit();
        repo.git("config", "filter.interleave.clean", "sleep 0.5 && " + edit + " && cat");
        repo.git("config", "filter.interleave.required", "true");
    }

    private static boolean contains(Path file, String text) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(text);
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void workingTreeStateCoversContentAndDirtiness() throws Exception {
        WorkingTree clean = capture();
        assertFalse(clean.dirty());
        repo.write("src/a.txt", "1\n");
        WorkingTree first = capture();
        repo.write("src/a.txt", "2\n");
        WorkingTree second = capture();
        assertTrue(first.dirty());
        assertEquals(first.changes(), second.changes());
        assertNotEquals(first.digests(), second.digests());
        repo.commit();
        WorkingTree committed = capture();
        assertFalse(committed.dirty());
        assertEquals(second.digests(), committed.digests());
        repo.write("gate.json", "x");
        assertFalse(capture().dirty());
        repo.delete("src/a.txt");
        assertTrue(capture().digests().containsKey("src/a.txt"));
        assertEquals(null, capture().digests().get("src/a.txt"));
    }

    private WorkingTree capture() throws Exception {
        return WorkingTree.capture(GitRepository.open(repo.root), base, new TreeMap<>(), path -> false,
                "gate.json"::equals);
    }
}
