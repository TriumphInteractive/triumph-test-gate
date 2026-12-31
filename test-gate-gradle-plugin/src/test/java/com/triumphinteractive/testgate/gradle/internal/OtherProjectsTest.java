package com.triumphinteractive.testgate.gradle.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.gradle.api.DefaultTask;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One covered project {@code :lib} and the sources of the unrelated {@code :tools}. */
class OtherProjectsTest {

    private static final List<String> SOURCES = List.of("lib/src", "tools/src");
    private static final Map<String, String> BUILT = Map.of("lib/build", ":lib", "lib/custom", ":lib",
            "app/build", ":app", "tools/build", ":tools");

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

    private TaskInputs inputs() {
        return new TaskInputs(SOURCES.stream().map(this::path).toList(), BUILT.keySet().stream().map(this::path).toList(),
                Set.of(path("lib/build/libs/declared.jar")));
    }

    private Task task(Class<? extends Task> type, Object... files) {
        Task task = project.getTasks().register("task" + project.getTasks().size(), type).get();
        task.getInputs().files(files);
        return task;
    }

    /** A compiler, another task, and a compiler with annotation processors. Each reads its files. */
    private OtherProjects.Answer ask(Object compiler, Object reader, Object processors) {
        TaskInputs inputs = inputs();
        inputs.keep(task(DefaultTask.class, compiler), TaskInputs.Kind.COMPILER, false);
        inputs.keep(task(DefaultTask.class, reader), TaskInputs.Kind.OTHER, false);
        JavaCompile compile = (JavaCompile) task(JavaCompile.class);
        compile.getOptions().setAnnotationProcessorPath(project.files(processors));
        inputs.keep(compile, TaskInputs.Kind.COMPILER, true);
        OtherProjects.Answer own = others(Map.of(), Map.of(":app", inputs)).ask(Map.of(), Map.of());
        // It makes no difference which project the tasks belong to.
        assertEquals(own, others(Map.of(), Map.of(":tools", inputs))
                .ask(Map.of(), Map.of(":tools", inputs.look(Map.of()))));
        return own;
    }

    private OtherProjects others(Map<String, String> writers, Map<String, TaskInputs> inputs) {
        return new OtherProjects(Map.of(path("lib/src"), ":lib"), Map.of(), Set.of(path("tools/src")), writers,
                BUILT.entrySet().stream().collect(Collectors.toMap(entry -> path(entry.getKey()), Map.Entry::getValue)),
                ":app", inputs);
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
        assertEquals(Map.of(":lib", ":task1 reads its sources"), answer.notes());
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
        TaskInputs inputs = inputs();
        Task task = task(DefaultTask.class, files(input));
        inputs.keep(task, TaskInputs.Kind.WRITER, false);
        return others(Map.of(task.getPath(), owner), Map.of(":app", inputs)).ask(Map.of(), Map.of());
    }

    /** One that runs before the plan tells itself. If it does not, a condition skipped it. */
    @Test
    void onlyATaskThatCanStillRunIsUnknown() {
        TaskInputs inputs = inputs();
        inputs.add(task(DefaultTask.class), TaskInputs.Kind.OTHER);
        OtherProjects others = others(Map.of(), Map.of(":app", inputs));
        OtherProjects.Answer answer = others.ask(Map.of(), Map.of());
        assertNotFollowed(true, answer);
        assertEquals(Map.of(":lib", ":task0 can run after testGatePlan, and only it knows whether it reads its sources"),
                answer.notes());
        assertNotFollowed(false, others.ask(Map.of(":task0", new TaskInputs.Reads(Set.of(), false)), Map.of()));

        Provider<CurrentBuild> build = project.getGradle().getSharedServices().registerIfAbsent("build",
                CurrentBuild.class, spec -> { });
        TaskInputs earlier = inputs();
        earlier.observe(task(DefaultTask.class, files("lib/src/A.java")), TaskInputs.Kind.OTHER, false, build);
        others = others(Map.of(), Map.of(":app", earlier));
        assertNotFollowed(false, others.ask(Map.of(), Map.of()));
        assertNotFollowed(true, others.ask(Map.of(":task1", new TaskInputs.Reads(Set.of(path("lib/src")), false)),
                Map.of()));
        assertNotFollowed(true, others.ask(Map.of(":task1", new TaskInputs.Reads(Set.of(), true)), Map.of()));
    }

    /** For example if somebody excludes the task that looks at them. */
    @Test
    void whatNobodyLookedAtIsAReason() {
        OtherProjects.Answer answer = others(Map.of(), Map.of(":app", inputs(), ":tools", inputs()))
                .ask(Map.of(), Map.of());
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
