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

    private static final List<String> SOURCES = List.of("lib/src", "tools/src");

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
        TaskInputs inputs = new TaskInputs(SOURCES.stream().map(this::path).toList(),
                Set.of(path("lib/build"), path("app/build")), compilers, Map.of(":app:processResources", readers),
                Set.of(), processors, Set.of(path("lib/build/libs/declared.jar")));
        OtherProjects.Answer own = others(Map.of(), Map.of(":app", inputs)).ask(Map.of());
        // It makes no difference which project the tasks belong to.
        assertEquals(own, others(Map.of(), Map.of(":tools", inputs)).ask(Map.of(":tools", inputs.look())));
        return own;
    }

    private OtherProjects others(Map<String, String> writers, Map<String, TaskInputs> inputs) {
        return new OtherProjects(Map.of(path("lib/src"), ":lib"), Map.of(), Set.of(path("tools/src")), writers,
                Map.of(path("lib/build"), ":lib", path("lib/custom"), ":lib", path("app/build"), ":app",
                        path("tools/build"), ":tools"), ":app", inputs);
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

    /** Such a task writes classes or resources, and nothing says whose code the file has. */
    @Test
    void anUndeclaredUseOfWhatAnotherProjectBuildsIsAReason() {
        assertNotFollowed(true, askWriter(":app", "lib/build/libs/lib.jar"));
        assertNotFollowed(true, askWriter(":app", "lib/custom"));
        assertNotFollowed(false, askWriter(":app", "app/build/generated"));
        assertNotFollowed(false, askWriter(":app", "tools/build/tool.txt"));
        assertNotFollowed(false, askWriter(":lib", "lib/build/libs/lib.jar"));
        // Another task may read it: only this one changes what the tests find.
        assertNotFollowed(false, ask(files(), files("lib/build/libs/lib.jar"), files()));
    }

    private OtherProjects.Answer askWriter(String owner, String input) {
        TaskInputs inputs = new TaskInputs(SOURCES.stream().map(this::path).toList(),
                Set.of(path("lib/build"), path("lib/custom"), path("app/build"), path("tools/build")), files(),
                Map.of(":x:write", files(input)), Set.of(":x:write"), files(), Set.of());
        return others(Map.of(":x:write", owner), Map.of(":app", inputs)).ask(Map.of());
    }

    /** For example if somebody excludes the task that looks at them. */
    @Test
    void whatNobodyLookedAtIsAReason() {
        TaskInputs inputs = new TaskInputs(Set.of(), Set.of(), files(), Map.of(), Set.of(), files(), Set.of());
        OtherProjects.Answer answer = others(Map.of(), Map.of(":app", inputs, ":tools", inputs)).ask(Map.of());
        assertNotFollowed(true, answer);
        assertEquals(Set.of(), answer.unrelatedDirs());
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
