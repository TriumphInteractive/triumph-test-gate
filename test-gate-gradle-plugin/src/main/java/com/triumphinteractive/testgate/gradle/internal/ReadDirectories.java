package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/** Tells which directories the inputs of tasks are in. */
final class ReadDirectories {

    private static final Logger LOGGER = Logging.getLogger(ReadDirectories.class);

    private ReadDirectories() {
    }

    /**
     * @param directories absolute paths
     * @param inputs      files and directories. Asking for them can fail, for example if a task has yet to make them
     * @return the directories that an input is in or that an input contains, or all of them if that is not known
     */
    static Set<String> among(Collection<String> directories, Iterable<File> inputs) {
        Set<String> result = new TreeSet<>();
        if (directories.isEmpty()) {
            return result;
        }
        try {
            Map<String, Place> places = new TreeMap<>();
            for (String directory : directories) {
                places.put(directory, Place.of(Path.of(directory)));
            }
            for (Place place : places(inputs)) {
                places.forEach((directory, other) -> {
                    if (place.overlaps(other)) {
                        result.add(directory);
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.info("The test gate cannot tell what a task reads, so it may be anything", e);
            result.addAll(directories);
        }
        return result;
    }

    /**
     * Where files and directories are, and where every link inside of these directories leads to.
     *
     * @throws IOException if that cannot be told, for example for a link that leads nowhere
     */
    static List<Place> places(Iterable<File> inputs) throws IOException {
        List<Place> result = new ArrayList<>();
        Deque<Path> open = new ArrayDeque<>();
        for (File input : inputs) {
            open.add(input.toPath().toAbsolutePath().normalize());
        }
        Set<Path> seen = new HashSet<>();
        while (!open.isEmpty()) {
            Path path = open.remove();
            if (!seen.add(path)) {
                continue;
            }
            Place place = Place.of(path);
            result.add(place);
            Path real = place.real();
            if (Files.isDirectory(real) && (real.equals(path) || seen.add(real))) {
                open.addAll(links(real));
            }
        }
        return result;
    }

    /** The links below a directory. What is behind them is part of the input too. */
    private static List<Path> links(Path directory) throws IOException {
        List<Path> result = new ArrayList<>();
        Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) {
                // A junction of Windows is a directory and something else.
                if (attributes.isOther()) {
                    result.add(path);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink() || attributes.isOther()) {
                    result.add(path);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }
}
