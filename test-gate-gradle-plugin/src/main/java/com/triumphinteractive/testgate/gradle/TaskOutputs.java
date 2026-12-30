package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.gradle.api.Task;

/** What a task declares as its outputs. Use only while Gradle configures the build. */
final class TaskOutputs {

    private TaskOutputs() {
    }

    /** The files and directories that a task declares as its outputs. */
    static List<String> of(Task task) {
        try {
            return task.getOutputs().getFiles().getFiles().stream().map(File::getAbsolutePath).sorted().toList();
        } catch (RuntimeException e) {
            return List.of(CurrentBuild.UNKNOWN);
        }
    }

    /** Also if its outputs are not known yet: it may be one that writes there. */
    static boolean mayBeIn(Task task, Set<File> directories) {
        List<String> files = of(task);
        return files.contains(CurrentBuild.UNKNOWN) || overlap(files, directories);
    }

    static boolean areIn(Task task, Set<File> directories) {
        List<String> files = of(task);
        return !files.contains(CurrentBuild.UNKNOWN) && overlap(files, directories);
    }

    private static boolean overlap(List<String> files, Set<File> directories) {
        return files.stream().map(Path::of).anyMatch(file -> directories.stream().map(File::toPath)
                .anyMatch(directory -> file.startsWith(directory) || directory.startsWith(file)));
    }
}
