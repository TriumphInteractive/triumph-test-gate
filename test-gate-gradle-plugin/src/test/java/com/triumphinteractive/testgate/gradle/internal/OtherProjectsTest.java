package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.gradle.api.DefaultTask;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One covered project {@code :lib} and the sources of the unrelated {@code :tools}. */
class OtherProjectsTest {

    private static final Map<String, String> BUILT = Map.of("lib/build", ":lib", "lib/build/classes", ":lib",
            "lib/custom", ":lib", "app/build", ":app", "tools/build", ":tools");

    @TempDir
    Path directory;

    private Project project;
    private CurrentBuild build;
    private TaskInputs inputs;
    private int tasks;
    private final List<OtherProjects.Reader> readers = new ArrayList<>();

    @BeforeEach
    void project() throws Exception {
        project = ProjectBuilder.builder()
                .withProjectDir(Files.createDirectories(directory.resolve("app")).toFile()).build();
        build = project.getGradle().getSharedServices().registerIfAbsent("build", CurrentBuild.class, spec -> { })
                .get();
        inputs = new TaskInputs(List.of(path("lib/src"), path("tools/src")),
                BUILT.keySet().stream().map(this::path).toList(), Set.of(path("lib/build/libs/declared.jar")));
    }

    private String path(String name) {
        return directory.resolve(name).toFile().getAbsolutePath();
    }

    private FileCollection files(String... names) {
        return project.files(List.of(names).stream().map(this::path).toList());
    }

    private void add(Task task, String owner, boolean compiler, boolean user, List<String> disabled) {
        readers.add(new OtherProjects.Reader(task.getPath(), owner, compiler, user, user, disabled));
    }

    private void reads(String owner, boolean compiler, boolean user, FileCollection files) {
        Task task = project.getTasks().register("task" + tasks++, DefaultTask.class).get();
        task.getInputs().files(files);
        inputs.keep(task, user, false, false);
        add(task, owner, compiler, user, null);
    }

    private void processors(FileCollection files) {
        JavaCompile task = project.getTasks().register("task" + tasks++, JavaCompile.class).get();
        task.getOptions().setAnnotationProcessorPath(files);
        inputs.keep(task, false, true, false);
        add(task, ":app", true, false, null);
    }

    private OtherProjects.Answer ask() {
        inputs.look(build);
        return new OtherProjects(Map.of(path("lib/src"), ":lib"), Map.of(), Map.of(path("tools/src"), ":tools"),
                BUILT.entrySet().stream().collect(Collectors.toMap(entry -> path(entry.getKey()), Map.Entry::getValue)),
                Set.of(path("lib/build/classes")), readers, List.of()).ask(build.reads());
    }

    private void assertNotFollowed(boolean expected) {
        OtherProjects.Answer answer = ask();
        assertEquals(expected ? Set.of(path("lib/src")) : Set.of(), answer.notFollowedDirs(), answer.toString());
        assertEquals(expected ? Set.of(":lib") : Set.of(), answer.notes().keySet());
        readers.clear();
    }

    private void assertUnrelated(boolean expected) {
        assertEquals(expected ? Set.of(path("tools/src")) : Set.of(), ask().unrelatedDirs());
        readers.clear();
        inputs = new TaskInputs(List.of(path("lib/src"), path("tools/src")), List.of(), Set.of());
    }

    @Test
    void compilersMayReadTheSourcesOfTheirProjects() {
        reads(":lib", true, false, files("lib/src/A.java"));
        reads(":app", false, false, files("app/data"));
        assertNotFollowed(false);
        // Those of another project are no sources of its own, so nothing says what it does with them.
        reads(":app", true, false, files("lib/src/A.java"));
        assertNotFollowed(true);
    }

    /** For a directory that nothing should read, a compiler is a reader like any other. */
    @Test
    void anUnrelatedSourceHasNoReader() {
        reads(":lib", true, false, files("lib/src/A.java"));
        assertUnrelated(true);
        for (boolean compiler : List.of(true, false)) {
            project.getTasks().named("task0").configure(task -> task.getInputs().files(files("tools/src/T.java")));
            inputs.keep(project.getTasks().getByName("task0"), false, false, false);
            add(project.getTasks().getByName("task0"), ":app", compiler, false, null);
            assertUnrelated(false);
        }
    }

    @Test
    void anyOtherReaderOfASourceIsAReason() {
        reads(":app", false, false, files("lib/src/A.java"));
        assertEquals(Map.of(":lib", ":task0 reads its sources"), ask().notes());
        assertNotFollowed(true);
    }

    /** Nothing says whose code such a file has, and what a task makes with it. */
    @Test
    void aUseOfWhatACoveredProjectBuildsIsAReason() {
        String jar = "lib/build/libs/lib.jar";
        for (Object[] use : new Object[][] {{true, ":app", jar}, {true, ":app", "lib/custom"},
                {false, ":app", "app/build/generated"}, {false, ":app", "tools/build/tool.txt"},
                // The project itself may read what it makes, but not its classes.
                {false, ":lib", "lib/build/generated"}, {true, ":lib", "lib/build/classes/A.class"},
                {true, ":lib", "lib/build"}}) {
            reads((String) use[1], false, true, files((String) use[2]));
            assertNotFollowed((boolean) use[0]);
        }
        // For example a jar of the project.
        readers.add(new OtherProjects.Reader(":task5", ":lib", false, true, false, null));
        assertNotFollowed(false);
        // What becomes of it does not matter for some tasks.
        reads(":app", false, false, files(jar));
        assertNotFollowed(false);
    }

    /** No task of that project runs in this build, so the file is of another one. */
    @Test
    void aUseOfWhatAnUnrelatedProjectHasBuiltIsAReason() {
        reads(":app", false, false, files("tools/build/tool.txt"));
        reads(":app", false, true, files("app/build/generated"));
        assertUnrelated(true);
    }

    /** A plain file that this build makes does not say which project it is made from. */
    @Test
    void aProcessorMustDeclareItsTaskOrComeFromElsewhere() {
        processors(files("lib/build/libs/declared.jar", "vendor/library.jar"));
        assertNotFollowed(false);
        processors(files("lib/build/libs/other.jar"));
        assertNotFollowed(true);
    }

    @Test
    void whatCannotBeReadIsAReason() {
        FileCollection unknown = project.files((Callable<Object>) () -> {
            throw new IllegalStateException("not known yet");
        });
        processors(unknown);
        assertNotFollowed(true);
        assertUnrelated(true);
        reads(":app", false, false, unknown);
        OtherProjects.Answer answer = ask();
        assertEquals(Set.of(":lib"), answer.notes().keySet());
        assertEquals(Set.of(), answer.unrelatedDirs());
    }

    /** For example if a condition skipped it, or nobody can look at its inputs. */
    @Test
    void whatSaysNothingIsAReasonUnlessItIsSwitchedOffAndLeftNothing() throws Exception {
        Task task = project.getTasks().register("silent").get();
        List<String> outputs = List.of(path("app/build/one.txt"), path("app/build/two.txt"));
        for (List<String> nothing : List.of(List.<String>of(), outputs)) {
            add(task, ":app", false, false, nothing);
            assertNotFollowed(false);
            add(task, ":app", false, false, nothing);
            assertEquals(Set.of(path("tools/src")), ask().unrelatedDirs());
            readers.clear();
        }
        Files.createDirectories(directory.resolve("app/build"));
        Files.writeString(directory.resolve("app/build/two.txt"), "");
        for (List<String> something : List.of(outputs, List.of(CurrentBuild.UNKNOWN))) {
            add(task, ":app", false, false, something);
            assertEquals(Set.of(), ask().unrelatedDirs());
            assertNotFollowed(true);
        }
        add(task, ":app", false, false, null);
        OtherProjects.Answer answer = ask();
        assertTrue(answer.notes().get(":lib").startsWith("it is not known what :silent reads"), answer.toString());
        assertEquals(Set.of(), answer.unrelatedDirs());
        assertNotFollowed(true);
        // It can be switched on after all, and says so.
        build.read(":silent", new TaskInputs.Reads(Set.of(path("lib/src")), false));
        add(task, ":app", false, false, List.of());
        assertNotFollowed(true);
    }
}
