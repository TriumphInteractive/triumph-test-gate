package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Project;
import org.gradle.api.file.FileCollection;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One covered project {@code :lib} and the sources of the unrelated {@code :tools}. */
class OtherProjectsTest {

    @TempDir
    Path directory;

    private Project project;

    @BeforeEach
    void project() throws Exception {
        project = ProjectBuilder.builder()
                .withProjectDir(Files.createDirectories(directory.resolve("app")).toFile()).build();
    }

    private String path(String name) {
        return directory.resolve(name).toFile().getAbsolutePath();
    }

    private FileCollection files(String... names) {
        return project.files(List.of(names).stream().map(this::path).toList());
    }

    private OtherProjects.Answer ask(FileCollection compilers, FileCollection readers, FileCollection processors) {
        return new OtherProjects(Map.of(), Map.of(path("lib/src"), ":lib"), Map.of(), Set.of(path("tools/src")),
                compilers, Map.of(":app:processResources", readers), processors,
                Set.of(path("lib/build/libs/declared.jar")), Set.of(path("lib/build"), path("app/build"))).ask();
    }

    private void assertNotFollowed(boolean expected, OtherProjects.Answer answer) {
        assertEquals(expected ? Set.of(path("lib/src")) : Set.of(), answer.notFollowedDirs(), answer.toString());
        assertEquals(expected ? Set.of(":lib") : Set.of(), answer.notes().keySet());
    }

    @Test
    void compilersMayReadTheSourcesOfTheirProjects() {
        OtherProjects.Answer answer = ask(files("lib/src/A.java"), files("app/data"), files());
        assertNotFollowed(false, answer);
        assertEquals(Set.of(path("tools/src")), answer.unrelatedDirs());
        // For a directory that nothing should read, a compiler is a reader like any other.
        assertEquals(Set.of(), ask(files("tools/src/T.java"), files(), files()).unrelatedDirs());
        assertEquals(Set.of(), ask(files(), files("tools/src/T.java"), files()).unrelatedDirs());
    }

    @Test
    void anyOtherReaderOfASourceIsAReason() {
        OtherProjects.Answer answer = ask(files(), files("lib/src/A.java"), files());
        assertNotFollowed(true, answer);
        assertEquals(Map.of(":lib", ":app:processResources reads its sources"), answer.notes());
    }

    /** A plain file that this build makes does not say which project it is made from. */
    @Test
    void aProcessorMustDeclareItsTaskOrComeFromElsewhere() {
        assertNotFollowed(false, ask(files(), files(), files("lib/build/libs/declared.jar", "vendor/library.jar")));
        assertNotFollowed(true, ask(files(), files(), files("lib/build/libs/other.jar")));
    }

    @Test
    void whatCannotBeReadIsAReason() {
        FileCollection unknown = project.files((java.util.concurrent.Callable<File>) () -> {
            throw new IllegalStateException("not known yet");
        });
        assertNotFollowed(true, ask(files(), files(), unknown));
        assertNotFollowed(true, ask(files(), unknown, files()));
        assertEquals(Set.of(), ask(unknown, files(), files()).unrelatedDirs());
    }
}
