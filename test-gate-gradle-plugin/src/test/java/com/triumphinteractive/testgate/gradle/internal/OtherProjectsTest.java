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

    private static final Map<String, String> BUILT = Map.of("lib/build", ":lib", "lib/custom", ":lib",
            "app/build", ":app", "tools/build", ":tools");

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

    private void add(Task task, String owner, boolean compiler, boolean maker, boolean disabled) {
        readers.add(new OtherProjects.Reader(task.getPath(), owner, compiler, maker, disabled));
    }

    private void reads(String owner, boolean compiler, boolean maker, FileCollection files) {
        Task task = project.getTasks().register("task" + tasks++, DefaultTask.class).get();
        task.getInputs().files(files);
        inputs.keep(task, maker, false);
        add(task, owner, compiler, maker, false);
    }

    private void processors(FileCollection files) {
        JavaCompile task = project.getTasks().register("task" + tasks++, JavaCompile.class).get();
        task.getOptions().setAnnotationProcessorPath(files);
        inputs.keep(task, false, true);
        add(task, ":app", true, false, false);
    }

    private OtherProjects.Answer ask() {
        inputs.look(build);
        return new OtherProjects(Map.of(path("lib/src"), ":lib"), Map.of(), Set.of(path("tools/src")),
                BUILT.entrySet().stream().collect(Collectors.toMap(entry -> path(entry.getKey()), Map.Entry::getValue)),
                readers).ask(build.reads());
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
    }

    /** For a directory that nothing should read, a compiler is a reader like any other. */
    @Test
    void anUnrelatedSourceHasNoReader() {
        reads(":lib", true, false, files("lib/src/A.java"));
        assertUnrelated(true);
        for (boolean compiler : List.of(true, false)) {
            project.getTasks().named("task0").configure(task -> task.getInputs().files(files("tools/src/T.java")));
            inputs.keep(project.getTasks().getByName("task0"), false, false);
            add(project.getTasks().getByName("task0"), ":app", compiler, false, false);
            assertUnrelated(false);
        }
    }

    @Test
    void anyOtherReaderOfASourceIsAReason() {
        reads(":app", false, false, files("lib/src/A.java"));
        assertEquals(Map.of(":lib", ":task0 reads its sources"), ask().notes());
        assertNotFollowed(true);
    }

    /** Classes or resources are made with such a file, and nothing says whose code it has. */
    @Test
    void anUndeclaredUseOfWhatAnotherProjectBuildsIsAReason() {
        String jar = "lib/build/libs/lib.jar";
        for (Object[] use : new Object[][] {{true, ":app", jar}, {true, ":app", "lib/custom"},
                {false, ":app", "app/build/generated"}, {false, ":app", "tools/build/tool.txt"}, {false, ":lib", jar}}) {
            Task task = project.getTasks().maybeCreate("use");
            task.getInputs().files(files((String) use[2]));
            OtherProjects.Reader reader = new OtherProjects.Reader(":use", (String) use[1], false, true, false);
            build.read(":use", new TaskInputs.Reads(ReadDirectories.among(BUILT.keySet().stream().map(this::path)
                    .toList(), files((String) use[2])), false));
            readers.add(reader);
            assertNotFollowed((boolean) use[0]);
        }
        // Another task may read it: only what makes something that the tests find matters.
        reads(":app", false, false, files(jar));
        assertNotFollowed(false);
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
    void whatSaysNothingIsAReasonUnlessItIsSwitchedOff() {
        Task task = project.getTasks().register("silent").get();
        add(task, ":app", false, false, true);
        assertUnrelated(true);
        add(task, ":app", false, false, true);
        assertNotFollowed(false);
        add(task, ":app", false, false, false);
        OtherProjects.Answer answer = ask();
        assertTrue(answer.notes().get(":lib").startsWith("it is not known what :silent reads"), answer.toString());
        assertEquals(Set.of(), answer.unrelatedDirs());
        assertNotFollowed(true);
        // It can be switched on after all, and says so.
        build.read(":silent", new TaskInputs.Reads(Set.of(path("lib/src")), false));
        add(task, ":app", false, false, true);
        assertNotFollowed(true);
    }
}
