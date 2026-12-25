package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Submodules and other repositories inside the working tree. Git answers for them from an index of their own, so the
 * gate looks into each one itself.
 */
class NestedRepositoryTest {

    @TempDir
    Path temp;

    private TemporaryRepository repo;
    private TemporaryRepository lib;
    private String base;

    @BeforeEach
    void createRepositoryWithSubmodule() throws Exception {
        TemporaryRepository library = new TemporaryRepository(temp.resolve("library"));
        library.write("lib.txt", "1\n");
        library.write("docs/guide.txt", "guide\n");
        library.commit();
        repo = new TemporaryRepository(temp.resolve("repo"));
        repo.write("src/a.txt", "a\n");
        // Without conversion of line ends, as TemporaryRepository then configures it for the submodule.
        repo.git("-c", "core.autocrlf=false", "submodule", "add", "-q", library.root.toUri().toString(), "lib");
        base = repo.commit();
        lib = new TemporaryRepository(repo.root.resolve("lib"));
    }

    @Test
    void submoduleAtItsRecordedCommitIsNoChange() throws Exception {
        assertEquals(Map.of(), changes());
        WorkingTree tree = capture();
        assertFalse(tree.dirty());
        assertEquals(Map.of(), tree.digests());
    }

    @Test
    void flagsInTheIndexOfASubmoduleDoNotHideEdits() throws Exception {
        lib.git("update-index", "--assume-unchanged", "lib.txt");
        lib.git("update-index", "--skip-worktree", "docs/guide.txt");
        assertEquals(Map.of(), changes());

        repo.write("lib/lib.txt", "2\n");
        assertEquals("", lib.git("status", "--porcelain"), "Git itself does not see the edit");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        assertTrue(capture().dirty());

        repo.write("lib/lib.txt", "1\n");
        repo.write("lib/docs/guide.txt", "other\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        assertTrue(capture().dirty());
    }

    @Test
    void everyStateOfASubmoduleHasItsOwnDigest() throws Exception {
        Set<String> seen = new HashSet<>(Set.of(Digests.sha256("directory")));
        repo.write("lib/lib.txt", "2\n");
        assertTrue(seen.add(digestOfLib()), "an edit");
        assertEquals(digestOfLib(), digestOfLib(), "the same state gives the same digest");
        repo.write("lib/lib.txt", "3\n");
        assertTrue(seen.add(digestOfLib()), "a second edit of the same file");
        repo.write("lib/new.txt", "3\n");
        assertTrue(seen.add(digestOfLib()), "a file that the submodule does not track");
        repo.write("lib/new.txt", "4\n");
        assertTrue(seen.add(digestOfLib()), "its content");
        repo.delete("lib/docs/guide.txt");
        assertTrue(seen.add(digestOfLib()), "a deleted file");
        lib.git("add", "-A");
        String staged = digestOfLib();
        assertFalse(seen.add(staged), "staging changes no file");
        String recorded = lib.git("rev-parse", "HEAD").strip();
        lib.commit();
        assertTrue(seen.add(digestOfLib()), "another commit with the same files");
        assertTrue(capture().dirty());

        lib.git("checkout", "-q", recorded);
        assertEquals(Map.of(), changes());
        assertFalse(capture().dirty());
    }

    @Test
    void committedSubmoduleChangeIsNotDirtyButChangedSinceTheBase() throws Exception {
        repo.write("lib/lib.txt", "2\n");
        lib.commit();
        String head = repo.commit();
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        WorkingTree tree = capture();
        assertFalse(tree.dirty());
        assertEquals(List.of(new ChangedFile("lib", Status.MODIFIED)), tree.changes());
        assertEquals(head, tree.headCommit());

        repo.write("lib/lib.txt", "3\n");
        WorkingTree edited = capture();
        assertTrue(edited.dirty());
        assertNotEquals(tree.digests(), edited.digests());
    }

    @Test
    void submoduleThatIsNotCheckedOutCountsAsDeleted() throws Exception {
        Path clone = temp.resolve("clone");
        repo.git("clone", "-q", repo.root.toUri().toString(), clone.toString());
        GitRepository cloned = GitRepository.open(clone);
        assertEquals(Map.of("lib", Status.DELETED), GitRepositoryTest.statuses(GitRepositoryTest.state(clone, base)));
        WorkingTree tree = WorkingTree.capture(cloned, base, List.of(), path -> false, path -> false);
        assertTrue(tree.dirty());
        assertTrue(tree.digests().containsKey("lib"));
        assertEquals(null, tree.digests().get("lib"));

        repo.git("-C", clone.toString(), "submodule", "update", "-q", "--init");
        assertEquals(Map.of(), GitRepositoryTest.statuses(GitRepositoryTest.state(clone, base)));
    }

    @Test
    void removedOrReplacedSubmoduleIsAChange() throws Exception {
        deleteTree(repo.root.resolve("lib"));
        assertEquals(Map.of("lib", Status.DELETED), changes());
        repo.write("lib", "now a file\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        assertEquals(Digests.sha256(repo.root.resolve("lib")), capture().digests().get("lib"));
    }

    @Test
    void repositoryThatIsNotASubmoduleOfTheCommitIsAddedWithItsState() throws Exception {
        TemporaryRepository tool = new TemporaryRepository(repo.root.resolve("tool"));
        tool.write("tool.txt", "1\n");
        tool.commit();
        assertEquals(Map.of("tool", Status.ADDED), changes());
        String untracked = capture().digests().get("tool");
        tool.write("tool.txt", "2\n");
        String edited = capture().digests().get("tool");
        assertNotEquals(untracked, edited);
        assertNotEquals(Digests.sha256("directory"), edited);

        tool.write("tool.txt", "1\n");
        repo.git("add", "tool");
        assertEquals(Map.of("tool", Status.ADDED), changes());
        assertEquals(untracked, capture().digests().get("tool"), "staged as a submodule, same files");
        assertTrue(capture().dirty());
    }

    @Test
    void editInASubmoduleOfASubmoduleIsFound() throws Exception {
        TemporaryRepository deepest = new TemporaryRepository(temp.resolve("deepest"));
        deepest.write("deep.txt", "1\n");
        deepest.commit();
        lib.git("-c", "core.autocrlf=false", "submodule", "add", "-q", deepest.root.toUri().toString(), "deep");
        lib.commit();
        base = repo.commit();
        assertEquals(Map.of(), changes());

        new TemporaryRepository(repo.root.resolve("lib/deep")).git("update-index", "--assume-unchanged", "deep.txt");
        repo.write("lib/deep/deep.txt", "2\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        String first = digestOfLib();
        repo.write("lib/deep/deep.txt", "3\n");
        assertNotEquals(first, digestOfLib());
    }

    /**
     * A file that Git ignores takes part in the build if it is in a source directory, also inside a submodule. The
     * source directory can be below the submodule, the submodule itself, or a directory around it.
     */
    @Test
    void ignoredFilesOfASubmoduleAreListedWhereverTheSourceDirectoryIs() throws Exception {
        assertEquals(Map.of(), changes("lib/docs", "src"));
        repo.write("lib/docs/guide.txt", "other\n");
        assertEquals(Map.of("lib", Status.MODIFIED), changes("lib/docs", "src"));
        repo.write("lib/docs/guide.txt", "guide\n");

        repo.write(".git/modules/lib/info/exclude", "*.local\n");
        repo.write("lib/docs/secret.local", "1\n");
        repo.write("lib/other/secret.local", "1\n");
        String one = Digests.sha256("1\n");
        assertEquals(Map.of(), ignored("src"));
        assertEquals(Map.of("lib/docs/secret.local", one), ignored("lib/docs", "src"), "below the submodule");
        assertEquals(Map.of("lib/docs/secret.local", one, "lib/other/secret.local", one), ignored("lib"),
                "the submodule itself");
        assertEquals(Map.of("lib/docs/secret.local", one, "lib/other/secret.local", one), ignored(""),
                "a directory around the submodule");
        assertEquals(Map.of(), changes("lib"), "the submodule is as its commit");
        assertFalse(WorkingTree.capture(GitRepository.open(repo.root), base, List.of("lib"), path -> false,
                path -> false).dirty());

        repo.write("lib/docs/secret.local", "2\n");
        assertEquals(Map.of("lib/docs/secret.local", Digests.sha256("2\n")), ignored("lib/docs"));
        assertEquals(List.of(""), GitRepository.inside("a/b", List.of("x", "a")));
        assertEquals(List.of("c", "d/e"), GitRepository.inside("a/b", List.of("a/b/c", "a/bc", "a/b/d/e", "b")));
    }

    /** A source directory around a submodule that has a submodule of its own. */
    @Test
    void ignoredFilesOfASubmoduleInASubmoduleAreListed() throws Exception {
        TemporaryRepository deepest = new TemporaryRepository(temp.resolve("deepest"));
        deepest.write(".gitignore", "*.local\n");
        deepest.write("deep.txt", "1\n");
        deepest.commit();
        lib.git("-c", "core.autocrlf=false", "submodule", "add", "-q", deepest.root.toUri().toString(), "deep");
        lib.commit();
        base = repo.commit();
        repo.write("lib/deep/down/secret.local", "1\n");

        assertEquals(Map.of(), changes("lib"));
        assertEquals(Map.of("lib/deep/down/secret.local", Digests.sha256("1\n")), ignored("lib"));
        assertEquals(Map.of("lib/deep/down/secret.local", Digests.sha256("1\n")), ignored("lib/deep/down"));
        assertEquals(Map.of(), ignored("lib/docs"));
    }

    /** A repository that Git ignores, in a source directory: its state stands for its files. */
    @Test
    void ignoredRepositoryInASourceDirectoryIsListedWithItsState() throws Exception {
        repo.write(".gitignore", "src/tool/\n");
        base = repo.commit();
        TemporaryRepository tool = new TemporaryRepository(repo.root.resolve("src/tool"));
        tool.write("tool.txt", "1\n");
        tool.commit();
        assertEquals(Map.of(), changes("src"));
        Map<String, String> first = ignored("src");
        assertEquals(Set.of("src/tool"), first.keySet());
        tool.write("tool.txt", "2\n");
        assertNotEquals(first, ignored("src"));
        assertEquals(Map.of(), ignored("other"));
    }

    /**
     * Two repositories inside this one. While the second one is compared, a file of the first one changes and the edit
     * of the second one goes away: each looked clean at its moment, and the tree never was.
     */
    @Test
    void editOfOneRepositoryWhileAnotherIsComparedIsNotLost() throws Exception {
        TemporaryRepository tool = new TemporaryRepository(repo.root.resolve("tool"));
        tool.write(".gitattributes", "barrier filter=interleave\n");
        tool.write("barrier", "unchanged\n");
        tool.write("value", "clean\n");
        tool.commit();
        base = repo.commit();
        assertEquals(Map.of(), changes());

        // Git runs the filter when it reads the barrier of tool, which is after lib was compared.
        tool.write("value", "edit\n");
        tool.git("config", "filter.interleave.clean", "printf '2\\n' > ../lib/lib.txt && printf 'clean\\n' > value && cat");
        tool.git("config", "filter.interleave.required", "true");
        Map<String, Status> found = changes();
        assertEquals("2\n", Files.readString(repo.root.resolve("lib/lib.txt")));
        assertEquals("clean\n", Files.readString(repo.root.resolve("tool/value")));
        assertEquals(Map.of("lib", Status.MODIFIED), found);
    }

    /** A submodule whose directory has files but no repository: the files say nothing about a commit. */
    @Test
    void filesOfASubmoduleWithoutItsRepositoryHaveADigest() throws Exception {
        Files.delete(repo.root.resolve("lib/.git"));
        assertEquals(Map.of("lib", Status.MODIFIED), changes());
        String first = capture().digests().get("lib");
        repo.write("lib/lib.txt", "2\n");
        String second = capture().digests().get("lib");
        assertNotEquals(first, second);
        repo.write("lib/docs/new.txt", "2\n");
        assertNotEquals(second, capture().digests().get("lib"));
        assertTrue(capture().dirty());

        // Without any file it is a submodule that is not checked out.
        deleteTree(repo.root.resolve("lib/docs"));
        repo.delete("lib/lib.txt");
        assertEquals(Map.of("lib", Status.DELETED), changes());
    }

    @Test
    void repositoryWithoutCommitFailsWithItsName() throws Exception {
        TemporaryRepository fresh = new TemporaryRepository(repo.root.resolve("fresh"));
        fresh.write("file.txt", "1\n");
        ConfigurationException failure = assertThrows(ConfigurationException.class, this::changes);
        assertTrue(failure.getMessage().startsWith(fresh.root + " has no commit that is checked out."),
                failure.getMessage());
    }

    private Map<String, Status> changes(String... sourceDirs) {
        return GitRepositoryTest.statuses(GitRepositoryTest.state(repo.root, base, sourceDirs));
    }

    private Map<String, String> ignored(String... sourceDirs) {
        return GitRepositoryTest.state(repo.root, base, sourceDirs).ignored();
    }

    private WorkingTree capture() throws IOException {
        return WorkingTree.capture(GitRepository.open(repo.root), base, List.of("src"), path -> false,
                path -> false);
    }

    private String digestOfLib() throws IOException {
        WorkingTree tree = capture();
        assertEquals(List.of(new ChangedFile("lib", Status.MODIFIED)), tree.changes());
        return tree.digests().get("lib");
    }

    private static void deleteTree(Path directory) throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                file.toFile().setWritable(true);
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path visited, IOException failure) throws IOException {
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
