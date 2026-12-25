package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DigestsTest {

    private static final String ONE = "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865";

    @TempDir
    Path directory;

    private long now = 1_000_000_000_000L;

    private Path file(String content, long modified) throws IOException {
        Path file = directory.resolve("library.jar");
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.fromMillis(modified));
        return file;
    }

    @Test
    void readsAFileThatStaysAsItIsOnlyOnce() throws IOException {
        Digests digests = new Digests(() -> now);
        Path file = file("1\n", now - 60_000);
        assertEquals(ONE, digests.ofFile(file));

        // What the cache does not notice: the same size, and the old time put back. So the second answer is the
        // first one, which shows that the file was not read again.
        file("2\n", now - 60_000);
        assertEquals(ONE, digests.ofFile(file));
        // Everything else is a change.
        file("2\n", now - 59_000);
        assertNotEquals(ONE, digests.ofFile(file));
        file("1\n\n", now - 59_000);
        assertNotEquals(ONE, digests.ofFile(file));
        assertNotEquals(digests.ofFile(file("2\n", now - 59_000)), digests.ofFile(file("3\n\n", now - 59_000)));
    }

    /** A file system can count in seconds. A file that was just written can change again without a new time. */
    @Test
    void doesNotTrustAFileThatWasYoungWhenItWasRead() throws IOException {
        Digests digests = new Digests(() -> now);
        Path file = file("1\n", now - Digests.COARSEST_CLOCK_MILLIS);
        assertEquals(ONE, digests.ofFile(file));
        file("2\n", now - Digests.COARSEST_CLOCK_MILLIS);
        assertNotEquals(ONE, digests.ofFile(file));

        // Later the file is old enough, and is read once more and then kept.
        now += 60_000;
        String two = digests.ofFile(file);
        file("3\n", now - 60_000 - Digests.COARSEST_CLOCK_MILLIS);
        assertEquals(two, digests.ofFile(file));
    }

    @Test
    void aDirectoryIsItsFilesWithTheirNames() throws IOException {
        Digests digests = new Digests();
        Path tree = Files.createDirectories(directory.resolve("classes/demo"));
        Files.writeString(tree.resolve("A.class"), "a");
        String before = digests.of(directory.resolve("classes").toFile());
        assertEquals(before, new Digests().of(directory.resolve("classes").toFile()));
        Files.move(tree.resolve("A.class"), tree.resolve("B.class"));
        String renamed = digests.of(directory.resolve("classes").toFile());
        assertNotEquals(before, renamed);
        Files.writeString(tree.resolve("B.class"), "b!");
        assertNotEquals(renamed, digests.of(directory.resolve("classes").toFile()));
    }

    @Test
    void readsAnArchiveByItsTableOfContents() throws IOException {
        Path jar = directory.resolve("some.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("demo/"));
            out.putNextEntry(new JarEntry("demo/one.txt"));
            out.write("1\n".getBytes());
            out.putNextEntry(new JarEntry("two.txt"));
            out.write("2\n".getBytes());
        }
        Digests.Archive archive = new Digests().ofArchive(jar.toFile());
        assertEquals(List.of("demo/one.txt", "two.txt"), List.copyOf(archive.entries().keySet()));
        assertEquals(ONE, archive.entries().get("demo/one.txt"));
        assertEquals(Set.of(), archive.duplicates());
    }

    private Path withClassPath(String classPath) throws IOException {
        Path jar = directory.resolve("lib/some.jar");
        Files.createDirectories(jar.getParent());
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        // Not compressed, so that two manifests of one length give two files of one size.
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.setLevel(Deflater.NO_COMPRESSION);
            out.putNextEntry(new JarEntry(JarFile.MANIFEST_NAME));
            manifest.write(out);
        }
        Files.setLastModifiedTime(jar, FileTime.fromMillis(now - 60_000));
        return jar;
    }

    /** As the JVM resolves them: relative to the jar, and only files. The answer is kept like a digest. */
    @Test
    void readsTheClassPathOfAManifestAndKeepsIt() throws IOException {
        Digests digests = new Digests(() -> now);
        Path other = directory.resolve("other/absolute.jar");
        Path jar = withClassPath("a.jar  sub/b%20c.jar ../up.jar classes/ " + other.toUri()
                + " https://example.com/d.jar %zz");
        Path lib = directory.resolve("lib");
        List<java.io.File> expected = List.of(lib.resolve("a.jar").toFile(), lib.resolve("sub/b c.jar").toFile(),
                directory.resolve("up.jar").toFile(), lib.resolve("classes").toFile(), other.toFile());
        assertEquals(expected, digests.classPath(jar.toFile()));
        assertEquals("0 files read, 0 digests reused", digests.counts());

        // Rewritten in a way that the cache does not notice, to show that the manifest was not read again.
        withClassPath("x.jar  sub/b%20c.jar ../up.jar classes/ " + other.toUri() + " https://example.com/d.jar %zz");
        assertEquals(expected, digests.classPath(jar.toFile()));
        Files.setLastModifiedTime(jar, FileTime.fromMillis(now - 59_000));
        assertEquals(lib.resolve("x.jar").toFile(), digests.classPath(jar.toFile()).get(0));

        // No manifest, no such attribute, or no archive at all.
        assertEquals(List.of(), digests.classPath(file("1\n", now - 60_000).toFile()));
        Path plain = directory.resolve("plain.jar");
        new JarOutputStream(Files.newOutputStream(plain)).close();
        assertEquals(List.of(), digests.classPath(plain.toFile()));
    }

    /** No tool should write such an archive, and Gradle does when a build script asks for it. */
    @Test
    void anArchiveWithTwoEntriesOfOneNameHasTheContentThatAClassLoaderFinds() throws IOException {
        Path jar = directory.resolve("some.jar");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes)) {
            out.putNextEntry(new JarEntry("demo/one.txt"));
            out.write("1\n".getBytes());
            out.putNextEntry(new JarEntry("demo/two.txt"));
            out.write("2\n".getBytes());
        }
        // The stream refuses a second entry with a name that it has, so the name is changed afterwards.
        Files.write(jar, bytes.toString(StandardCharsets.ISO_8859_1).replace("demo/two.txt", "demo/one.txt")
                .getBytes(StandardCharsets.ISO_8859_1));

        Digests.Archive archive = new Digests().ofArchive(jar.toFile());
        assertEquals(Set.of("demo/one.txt"), archive.entries().keySet());
        assertEquals(Set.of("demo/one.txt"), archive.duplicates());
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null);
                InputStream found = loader.getResourceAsStream("demo/one.txt")) {
            Path copy = directory.resolve("found.txt");
            Files.copy(found, copy);
            assertEquals(new Digests().ofFile(copy), archive.entries().get("demo/one.txt"));
        }
    }
}
