package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the manifest of a jar adds to a class path is whatever the JVM loads from. So the files that the gate follows
 * are compared here with the files that a class loader of the JVM of this test finds something in, reference by
 * reference, on the system and the version of Java that the test runs with.
 */
class ManifestClassPathTest {

    @TempDir
    Path directory;

    private final Map<File, String> markers = new HashMap<>();
    private TestClassPaths classPaths;

    @BeforeEach
    void files() throws IOException {
        directory = directory.toRealPath();
        Project project = ProjectBuilder.builder()
                .withProjectDir(Files.createDirectories(directory.resolve("project")).toFile()).build();
        classPaths = new TestClassPaths(Map.of(), Map.of(), Map.of(), project.files());
        jar("vendor/support.jar", "nested.jar", "plain");
        jar("vendor/nested.jar", null, "nested of plain");
        jar("vendor/lib/support.jar", "nested.jar", "lib");
        jar("vendor/lib/nested.jar", null, "nested of lib");
        jar("other.jar", null, "parent");
        jar("vendor/with space.jar", null, "space");
        Path classes = Files.createDirectories(directory.resolve("vendor/classes"));
        Files.writeString(classes.resolve("marker-directory.txt"), "1");
        markers.put(classes.toFile(), "directory");
    }

    /**
     * The JVM keeps a jar open whose manifest it gave up, until the garbage collector comes by, and Windows does not
     * delete an open file.
     */
    @AfterEach
    void release() throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            boolean left = false;
            for (File file : markers.keySet()) {
                left |= file.isFile() && !file.delete();
            }
            if (!left) {
                return;
            }
            System.gc();
            Thread.sleep(50);
        }
    }

    /** A jar with one resource, whose name says which jar it is. */
    private File jar(String path, String classPath, String marker) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (classPath != null) {
            manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        }
        Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            out.putNextEntry(new JarEntry("marker-" + marker.replace(' ', '-') + ".txt"));
            out.write('1');
        }
        // The jar under test is not what its manifest leads to. It is kept for the end of the test.
        markers.put(file.toFile(), marker);
        return file.toFile();
    }

    /** The files that a class loader of this JVM finds something in, apart from the jar itself. */
    private Set<String> loaded(File jar) throws IOException {
        Set<String> result = new TreeSet<>();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toURI().toURL()}, null)) {
            for (String marker : markers.values()) {
                if (loader.getResource("marker-" + marker.replace(' ', '-') + ".txt") != null) {
                    result.add(marker);
                }
            }
        }
        result.remove("own");
        return result;
    }

    /** The files that the gate has on the class path after the jar. */
    private Set<String> followed(File jar) {
        Set<String> result = new TreeSet<>();
        List<File> files = classPaths.files(List.of(jar), new Digests());
        assertEquals(jar, files.get(0));
        for (File file : files.subList(1, files.size())) {
            assertTrue(markers.containsKey(file), file + " of " + files);
            result.add(markers.get(file));
        }
        return result;
    }

    @Test
    void followsTheFilesThatTheJvmLoadsFrom() throws IOException {
        String other = directory.resolve("other.jar").toUri().toString();
        List<String> references = List.of("support.jar", "lib/support.jar", "lib\\support.jar", "./support.jar",
                "../other.jar", "..\\other.jar", "with%20space.jar", "classes/", "classes", "support.jar/",
                "file:support.jar", other, "http://example.invalid/x.jar", "support.jar?x", "support.jar#part",
                "c:x.jar support.jar", "unknown:x.jar support.jar", "lib//support.jar", "\\support.jar",
                "//localhost" + directory.resolve("other.jar").toUri().getPath(), "lib/../support.jar",
                "support.jar\tlib/support.jar ../other.jar", "missing.jar classes/ support.jar");
        int number = 0;
        for (String reference : references) {
            File jar = jar("vendor/library" + number++ + ".jar", reference, "own");
            assertEquals(loaded(jar), followed(jar), "Class-Path: " + reference);
        }
        // So that the comparison is not one of nothing with nothing.
        assertEquals(Set.of("plain", "nested of plain"), followed(directory.resolve("vendor/library0.jar").toFile()));
        assertEquals(Set.of("parent"), followed(directory.resolve("vendor/library4.jar").toFile()));
        assertEquals(Set.of("directory"), followed(directory.resolve("vendor/library7.jar").toFile()));
        assertEquals(Set.of(), followed(directory.resolve("vendor/library15.jar").toFile()));
        assertEquals(Set.of("directory", "plain", "nested of plain"),
                followed(directory.resolve("vendor/library22.jar").toFile()));
    }

    /** Java 21 fails on such a reference when a class is looked for, and Java 25 ignores it. */
    @Test
    void aReferenceThatTheVersionsOfJavaReadDifferentlyIsRefused() throws IOException {
        File jar = jar("vendor/library.jar", "support.jar %zz.jar", "own");

        GradleException refused = assertThrows(GradleException.class, () -> followed(jar));

        assertTrue(refused.getMessage().contains("library.jar adds to the class path with '%zz.jar' (Class-Path): a "
                + "percent sign there starts no escape"), refused.getMessage());
        // A library whose manifest names files that are not there is nothing special.
        assertFalse(followed(jar("vendor/ordinary.jar", "commons.jar lib/more-1.0.jar", "own")).contains("plain"));
    }
}
