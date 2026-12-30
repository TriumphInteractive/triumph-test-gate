package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestClassPathsTest {

    private static final String ONE = "4355a46b19d348dc2f57c046f8ef63d4538ebb936000f3c9ee954a27460dd865";

    @TempDir
    Path directory;

    private File classes;
    private File resources;
    private File jar;
    private File library;
    private File recorder;
    private TestClassPaths classPaths;
    /** The same files, if the project with the gate only uses them. */
    private TestClassPaths ofAnotherProject;

    @BeforeEach
    void project() throws IOException {
        // The JVM resolves what a manifest names from the real place of the jar.
        directory = directory.toRealPath();
        classes = write("build/classes/java/main/demo/A.class", "1\n").getParentFile().getParentFile();
        resources = write("build/resources/main/note.txt", "1\n").getParentFile();
        jar = directory.resolve("build/libs/sample.jar").toFile();
        library = write("libs/library.jar", "1\n");
        recorder = write("libs/test-gate-runtime.jar", "agent");
        Project project = ProjectBuilder.builder()
                .withProjectDir(Files.createDirectories(directory.resolve("project")).toFile()).build();
        classPaths = new TestClassPaths(
                Map.of(classes, "build:classes/java/main", resources, "build:resources/main"),
                Map.of(jar, List.of(classes, resources)), Map.of(), project.files(recorder));
        ofAnotherProject = new TestClassPaths(
                Map.of(classes, ":lib/build:classes/java/main", resources, ":lib/build:resources/main"),
                Map.of(jar, List.of(classes, resources)), Map.of(jar, ":lib/sample.jar"), project.files(recorder));
    }

    private File write(String path, String content) throws IOException {
        Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file.toFile();
    }

    private void jar(Map<String, String> entries) throws IOException {
        Files.createDirectories(jar.toPath().getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue().getBytes());
            }
        }
    }

    private static Map<String, String> entries(String... namesAndContents) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            result.put(namesAndContents[i], namesAndContents[i + 1]);
        }
        return result;
    }

    private List<String> entries(File... classpath) {
        return classPaths.entries(List.of(classpath), ":integrationTest", new Digests());
    }

    @Test
    void namesTheDirectoriesOfTheProjectInTheirPlaceAndDigestsLibraries() {
        File missing = directory.resolve("gone.jar").toFile();
        File notYet = directory.resolve("build/resources/test").toFile();
        TestClassPaths withMore = new TestClassPaths(
                Map.of(classes, "build:classes/java/main", notYet, "build:resources/test"), Map.of(), Map.of(),
                ProjectBuilder.builder().withProjectDir(directory.resolve("project").toFile()).build()
                        .files(recorder));
        assertEquals(List.of("build:resources/test (project)", "library.jar " + ONE, "build:classes/java/main (project)"),
                withMore.entries(List.of(notYet, library, missing, classes, recorder), ":test", new Digests()));
        assertEquals("library.jar", TestClassPaths.name("library.jar " + ONE));
        assertEquals("build:classes/java/main", TestClassPaths.name("build:classes/java/main (project)"));
    }

    /** A copy of a file in the directories is their business, so an edit of a resource changes nothing here. */
    @Test
    void aJarThatCopiesTheDirectoriesIsOnlyItsName() throws IOException {
        jar(entries("demo/", "", "demo/A.class", "1\n", "note.txt", "1\n"));
        assertEquals(List.of("sample.jar (project)", "library.jar " + ONE), entries(jar, library));
        write("build/resources/main/note.txt", "2\n");
        jar(entries("demo/A.class", "1\n", "note.txt", "2\n"));
        assertEquals(List.of("sample.jar (project)"), entries(jar));
    }

    @Test
    void whatElseTheJarHasIsListedWithItsContent() throws IOException {
        write("build/resources/main/only-here.txt", "x");
        jar(entries("META-INF/MANIFEST.MF", "1\n", "META-INF/LICENSE", "free", "demo/A.class", "1\n",
                "note.txt", "filtered"));
        List<String> entries = entries(jar);
        assertEquals(5, entries.size(), entries.toString());
        assertEquals("sample.jar (project)", entries.get(0));
        assertTrue(entries.get(1).startsWith("sample.jar!META-INF/LICENSE "), entries.toString());
        assertEquals("sample.jar!META-INF/MANIFEST.MF " + ONE, entries.get(2));
        assertTrue(entries.get(3).startsWith("sample.jar!note.txt "), entries.toString());
        assertEquals("sample.jar!only-here.txt absent", entries.get(4));

        jar(entries("META-INF/MANIFEST.MF", "2\n", "META-INF/LICENSE", "free", "demo/A.class", "1\n",
                "note.txt", "filtered"));
        List<String> changed = entries(jar);
        assertEquals(entries.get(1), changed.get(1));
        assertTrue(!entries.get(2).equals(changed.get(2)), changed.toString());
    }

    @Test
    void theClassesOfTheJarMustBeTheCompiledClasses() throws IOException {
        write("build/classes/java/main/demo/B.class", "b");
        write("build/classes/java/main/demo/C.class", "c");
        jar(entries("demo/A.class", "other", "demo/C.class", "c", "demo/D.class", "d",
                "META-INF/versions/21/demo/C.class", "c"));
        GradleException failure = assertThrows(GradleException.class, () -> entries(jar));
        assertTrue(failure.getMessage().contains("The test gate cannot follow :integrationTest: its class path has "
                + "sample.jar of this project, and the classes in that jar are not the compiled classes of the "
                + "project: META-INF/versions/21/demo/C.class is a class for one version of Java, "
                + "demo/A.class has other code in the jar, demo/B.class is not in the jar, "
                + "demo/D.class is only in the jar. "), failure.getMessage());
    }

    private File archive(String path, String classPath) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (classPath != null) {
            manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        }
        Path file = directory.resolve(path);
        Files.createDirectories(file.getParent());
        new JarOutputStream(Files.newOutputStream(file), manifest).close();
        return file.toFile();
    }

    /**
     * The JVM loads from the files that the manifest of a jar names, relative to the jar, and from those that these
     * name in turn. A file that is not there, and a reference that is no file, are nothing to it.
     */
    @Test
    void filesThatAManifestNamesAreEntriesAfterTheirJar() throws IOException {
        File vendor = archive("vendor/library.jar",
                "support.jar missing.jar sub/deep%20one.jar https://example.com/remote.jar ../build/classes/java/main/");
        // Back to the first one: a circle must end.
        File support = archive("vendor/support.jar", "library.jar");
        File deep = archive("vendor/sub/deep one.jar", null);
        Digests digests = new Digests();
        assertEquals(List.of(
                "library.jar " + digests.of(vendor),
                "library.jar -> support.jar " + digests.of(support),
                "library.jar -> support.jar -> library.jar " + digests.of(vendor),
                "library.jar -> deep one.jar " + digests.of(deep),
                "library.jar -> build:classes/java/main (project)",
                "library.jar " + ONE), entries(vendor, library));
        assertEquals("library.jar -> deep one.jar", TestClassPaths.name("library.jar -> deep one.jar " + ONE));

        // The jar of the project is no exception, and what it names follows the same rules.
        Files.createDirectories(jar.toPath().getParent());
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, "../../vendor/sub/deep%20one.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()), manifest)) {
            out.putNextEntry(new JarEntry("demo/A.class"));
            out.write("1\n".getBytes());
            out.putNextEntry(new JarEntry("note.txt"));
            out.write("1\n".getBytes());
        }
        List<String> own = entries(jar);
        assertEquals(3, own.size(), own.toString());
        assertEquals("sample.jar (project)", own.get(0));
        assertTrue(own.get(1).startsWith("sample.jar!META-INF/MANIFEST.MF "), own.toString());
        assertEquals("sample.jar -> deep one.jar " + digests.of(deep), own.get(2));
    }

    /** The jar of another project has the path of that project in its name, and whatever it lacks is an entry. */
    @Test
    void aJarOfAnotherProjectIsNamedWithThatProject() throws IOException {
        write("build/resources/main/only-here.txt", "x");
        write("build/classes/java/main/demo/B.class", "b");
        jar(entries("META-INF/MANIFEST.MF", "1\n", "demo/A.class", "1\n", "note.txt", "1\n"));
        assertEquals(List.of(":lib/sample.jar (project)", ":lib/sample.jar!META-INF/MANIFEST.MF " + ONE,
                ":lib/sample.jar!demo/B.class absent", ":lib/sample.jar!only-here.txt absent",
                ":lib/build:classes/java/main (project)"), ofAnotherProject(jar, classes));
        assertEquals(List.of(":lib/sample.jar"), List.copyOf(ofAnotherProject.jarNames()));
        assertEquals(List.of("sample.jar"), List.copyOf(classPaths.jarNames()));
    }

    /** Such a jar is a library: any other content of it is another class path. */
    @Test
    void aJarOfAnotherProjectWithOtherCodeIsALibrary() throws IOException {
        for (Map<String, String> content : List.of(entries("demo/A.class", "other"),
                entries("demo/A.class", "1\n", "demo/D.class", "d"),
                entries("demo/A.class", "1\n", "META-INF/versions/21/demo/A.class", "1\n"))) {
            jar(content);
            assertEquals(List.of(":lib/sample.jar " + new Digests().of(jar)), ofAnotherProject(jar));
        }
    }

    @Test
    void aJarOfAnotherProjectThatIsNotThereIsNoEntry() {
        assertEquals(List.of(":lib/build:classes/java/main (project)"), ofAnotherProject(jar, classes));
    }

    private List<String> ofAnotherProject(File... classpath) {
        return ofAnotherProject.entries(List.of(classpath), ":test", new Digests());
    }

    @Test
    void aJarOfTheProjectMustBeThere() {
        GradleException failure = assertThrows(GradleException.class, () -> entries(jar));
        assertTrue(failure.getMessage().contains("sample.jar of this project, but there is no such file"),
                failure.getMessage());
    }
}
