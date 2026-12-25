package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ForkJoinPool;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourcesDigestTest {

    private static final Set<String> READING = Set.of(SourcesDigest.class.getName(), FileContent.class.getName());

    @TempDir
    Path temp;

    private ProjectLayout layout() {
        return new ProjectLayout(temp, temp, List.of(), new TreeMap<>(), List.of(temp.resolve("src/main/java")),
                List.of(temp.resolve("src/test/java")), List.of(temp.resolve("src/main/resources")), List.of(),
                new TreeSet<>());
    }

    private Path write(String path, String content) throws IOException {
        Path file = temp.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    @Test
    void digestStandsForNamesAndContentOfAllFiles() throws IOException {
        for (int i = 200; i > 0; i--) {
            write("src/main/java/p/C" + i + ".java", "class C" + i + " { }");
        }
        write("src/test/java/p/T.java", "class T { }");
        Path resource = write("src/main/resources/data.txt", "1");
        String digest = SourcesDigest.of(layout());
        for (int i = 0; i < 5; i++) {
            assertEquals(digest, SourcesDigest.of(layout()));
        }
        Files.writeString(resource, "2");
        String edited = SourcesDigest.of(layout());
        assertNotEquals(digest, edited);
        Files.move(resource, resource.resolveSibling("other.txt"));
        assertNotEquals(edited, SourcesDigest.of(layout()));
        write("src/other/unrelated.txt", "x");
        Files.move(resource.resolveSibling("other.txt"), resource);
        assertEquals(edited, SourcesDigest.of(layout()));
    }

    @Test
    void filesAreNamedAsOnDiskWithTheDigestOfTheirBytes() throws IOException {
        write("src/main/java/p/Main.java", "class Main { }\r\n");
        write("src/main/resources/Data.TXT", "1");
        write("src/main/resources/nested/.git/config", "a repository inside");
        write("src/main/resources/nested/file.txt", "2");
        write("src/main/resources/.git", "gitdir: elsewhere");
        write("other/unrelated.txt", "x");
        Map<String, String> expected = Map.of("src/main/java/p/Main.java", Digests.sha256("class Main { }\r\n"),
                "src/main/resources/Data.TXT", Digests.sha256("1"),
                "src/main/resources/nested/file.txt", Digests.sha256("2"));
        assertEquals(expected, SourcesDigest.digests(SourcesDigest.files(layout()), UnaryOperator.identity()));
        assertEquals(LineEnding.CRLF, SourcesDigest.files(layout()).get("src/main/java/p/Main.java").ending());
        assertEquals(Map.of("src/main/resources/Data.TXT", "stored " + Digests.sha256("1")), SourcesDigest.digests(
                new TreeMap<>(Map.of("src/main/resources/Data.TXT", FileContent.of(temp.resolve(
                        "src/main/resources/Data.TXT")))), digest -> "stored " + digest));

        // Where names differ only in case, a request can spell a directory in another way than the disk does.
        Path spelledOtherwise = temp.resolve("SRC/MAIN/Resources");
        if (Files.exists(spelledOtherwise)) {
            assertEquals(expected.keySet(), SourcesDigest.files(new ProjectLayout(temp, temp, List.of(),
                    new TreeMap<>(), List.of(temp.resolve("src/main/java")), List.of(), List.of(spelledOtherwise),
                    List.of(), new TreeSet<>())).keySet());
        }
    }

    /** The path must not depend on where the repository lies on a machine: a baseline keeps it. */
    @Test
    void fileOutsideOfTheRepositoryIsNamedRelativeToIt() throws IOException {
        write("shared/src/Shared.java", "class Shared { }");
        write("repo/src/main/java/Main.java", "class Main { }");
        Path repo = temp.resolve("repo");
        ProjectLayout layout = new ProjectLayout(repo, repo, List.of(), new TreeMap<>(),
                List.of(repo.resolve("src/main/java"), temp.resolve("shared/src")), List.of(), List.of(), List.of(),
                new TreeSet<>());
        assertEquals(Set.of("../shared/src/Shared.java", "src/main/java/Main.java"),
                SourcesDigest.files(layout).keySet());
    }

    /** A build reads through a link to a directory, so the files behind it count under the path that it reads. */
    @Test
    void filesBehindALinkToADirectoryAreNamedBelowTheLink() throws Exception {
        Path target = write("generated/message.txt", "1").getParent();
        write("generated/deep/other.txt", "2");
        write("generated/.git/config", "a repository behind the link");
        Path link = Files.createDirectories(temp.resolve("src/main/resources")).resolve("data");
        int kinds = 0;
        for (Links kind : Links.values()) {
            if (!kind.create(link, target)) {
                continue;
            }
            kinds++;
            assertEquals(Map.of("src/main/resources/data/message.txt", Digests.sha256("1"),
                    "src/main/resources/data/deep/other.txt", Digests.sha256("2")),
                    SourcesDigest.digests(SourcesDigest.files(layout()), UnaryOperator.identity()), kind.name());
            String before = SourcesDigest.of(layout());
            Files.writeString(target.resolve("message.txt"), "3");
            assertNotEquals(before, SourcesDigest.of(layout()), kind.name());
            Files.writeString(target.resolve("message.txt"), "1");
            Files.delete(link);
        }
        assumeTrue(kinds > 0, "This user cannot create a link to a directory");
    }

    @Test
    void sourceDirectoryThatIsALinkIsFollowed() throws Exception {
        Path target = write("elsewhere/java/p/Main.java", "class Main { }").getParent().getParent();
        Path link = Files.createDirectories(temp.resolve("src/main")).resolve("java");
        int kinds = 0;
        for (Links kind : Links.values()) {
            if (!kind.create(link, target)) {
                continue;
            }
            kinds++;
            assertEquals(Map.of("src/main/java/p/Main.java", Digests.sha256("class Main { }")),
                    SourcesDigest.digests(SourcesDigest.files(layout()), UnaryOperator.identity()), kind.name());
            Files.delete(link);
        }
        assumeTrue(kinds > 0, "This user cannot create a link to a directory");
    }

    /** Two links to one directory are no loop, and neither is a link to a directory beside the one it lies in. */
    @Test
    void linkThatLeadsBackIntoItsOwnDirectoryFailsWithItsName() throws Exception {
        Path sources = write("src/main/java/p/Main.java", "class Main { }").getParent().getParent();
        Path shared = write("shared/Shared.java", "class Shared { }").getParent();
        int kinds = 0;
        for (Links kind : Links.values()) {
            Path first = sources.resolve("p/first");
            if (!kind.create(first, shared)) {
                continue;
            }
            kinds++;
            Path second = sources.resolve("q");
            kind.create(second, shared);
            assertEquals(Set.of("src/main/java/p/Main.java", "src/main/java/p/first/Shared.java",
                    "src/main/java/q/Shared.java"), SourcesDigest.files(layout()).keySet(), kind.name());

            Path back = shared.resolve("back");
            kind.create(back, sources.resolve("p"));
            IOException failure = assertThrows(IOException.class, () -> SourcesDigest.files(layout()), kind.name());
            Path loop = sources.toRealPath(LinkOption.NOFOLLOW_LINKS).resolve("p/first/back");
            assertEquals("The link " + loop + " leads to " + sources.toRealPath().resolve("p") + ", which contains "
                    + "it, so the files below it have no end.", failure.getMessage(), kind.name());
            for (Path link : List.of(back, first, second)) {
                Files.delete(link);
            }
        }
        assumeTrue(kinds > 0, "This user cannot create a link to a directory");
    }

    /**
     * Two files cannot be read, and large files stand before, between, and after them. Whichever thread fails first,
     * the message names the first file by path, and nothing still reads when the caller has its answer.
     */
    @Test
    void failureNamesTheFirstFileByPathAndLeavesNoReadBehind() throws Exception {
        Path large = Files.write(Files.createDirectories(temp.resolve("src/main/java/a")).resolve("0.bin"),
                new byte[4 * 1024 * 1024]);
        for (String directory : List.of("a", "c", "e")) {
            Files.createDirectories(temp.resolve("src/main/java/" + directory));
            for (int i = 1; i < 6; i++) {
                Files.createLink(temp.resolve("src/main/java/" + directory + "/" + i + ".bin"), large);
            }
        }
        Path first = write("src/main/java/b/Locked.java", "class Locked { }");
        Path second = write("src/main/java/d/Locked.java", "class Locked { }");
        List<AutoCloseable> locks = List.of(unreadable(first), unreadable(second));
        try (ForkJoinPool pool = new ForkJoinPool(2)) {
            for (int i = 0; i < 10; i++) {
                boolean stillReading = pool.submit(() -> {
                    IOException failure = assertThrows(IOException.class, () -> SourcesDigest.of(layout()));
                    // The path is the one on disk, which can be spelled in another way than the one that was given.
                    assertTrue(failure.getMessage().startsWith("Cannot read " + first.toRealPath() + " ("),
                            failure.getMessage());
                    return Thread.getAllStackTraces().values().stream().flatMap(Arrays::stream)
                            .anyMatch(frame -> READING.contains(frame.getClassName()));
                }).get();
                assertFalse(stillReading, "a thread still reads after the failure was reported");
            }
        } finally {
            for (AutoCloseable lock : locks) {
                lock.close();
            }
        }
        assertEquals(SourcesDigest.of(layout()), SourcesDigest.of(layout()));
    }

    /** Windows refuses to read a file that is locked. Elsewhere a lock is advisory, and the permissions do it. */
    private static AutoCloseable unreadable(Path file) throws IOException {
        if (!Files.getFileStore(file).supportsFileAttributeView("posix")) {
            FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE);
            FileLock lock = channel.lock();
            return () -> {
                lock.release();
                channel.close();
            };
        }
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
        assumeFalse(Files.isReadable(file), "This user reads every file");
        return () -> Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }
}
