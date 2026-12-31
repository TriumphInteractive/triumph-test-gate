package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.CurrentBuild;
import com.triumphinteractive.testgate.gradle.internal.Place;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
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

    /** Writes to one of the directories, or its outputs are not known yet: it may be one that does. */
    static Predicate<Task> mayBeIn(Collection<File> directories) {
        return in(directories, true);
    }

    static Predicate<Task> areIn(Collection<File> directories) {
        return in(directories, false);
    }

    private static Predicate<Task> in(Collection<File> directories, boolean unknown) {
        List<Place> places = new ArrayList<>();
        try {
            for (File directory : directories) {
                places.add(Place.of(directory.toPath()));
            }
        } catch (IOException e) {
            return task -> unknown;
        }
        return task -> {
            try {
                for (String file : of(task)) {
                    if (file.equals(CurrentBuild.UNKNOWN)) {
                        return unknown;
                    }
                    Place place = Place.of(Path.of(file));
                    if (places.stream().anyMatch(place::overlaps)) {
                        return true;
                    }
                }
                return false;
            } catch (IOException e) {
                return unknown;
            }
        };
    }
}
