package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TaskOutputsTest {

    @TempDir
    Path directory;

    private Project project;

    private void assertIn(boolean known, boolean possible, Object output) {
        Task task = project.getTasks().register("task" + project.getTasks().size()).get();
        if (output != null) {
            task.getOutputs().file(output);
        }
        List<File> classes = List.of(directory.resolve("classes").toFile());
        assertEquals(known, TaskOutputs.areIn(classes).test(task));
        assertEquals(possible, TaskOutputs.mayBeIn(classes).test(task));
    }

    @Test
    void anOutputIsInADirectoryAlsoThroughALink() throws Exception {
        project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build();
        Files.createDirectories(directory.resolve("classes/demo"));
        try (TestLinks links = new TestLinks()) {
            links.add(directory.resolve("alias"), directory.resolve("classes"));
            assertIn(true, true, "classes/demo/One.class");
            assertIn(true, true, "alias/demo/One.class");
            assertIn(false, false, "classes-of-others/One.class");
            assertIn(false, false, null);
            assertIn(false, true, (Callable<Object>) () -> {
                throw new IllegalStateException("not known yet");
            });
        }
    }
}
