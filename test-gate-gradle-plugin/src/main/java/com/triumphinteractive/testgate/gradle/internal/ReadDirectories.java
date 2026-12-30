package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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

/** Tells which directories the inputs of tasks are in. */
final class ReadDirectories {

    private ReadDirectories() {
    }

    /**
     * Compares the paths as they are written and the places that they lead to: a link, another case, or a short name
     * can stand for the same file.
     *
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
            Map<String, List<Path>> places = new TreeMap<>();
            for (String directory : directories) {
                Path path = Path.of(directory).normalize();
                places.put(directory, List.of(path, real(path)));
            }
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
                Path real = real(path);
                places.forEach((directory, names) -> {
                    if (names.stream().anyMatch(name -> overlap(path, name) || overlap(real, name))) {
                        result.add(directory);
                    }
                });
                if (Files.isDirectory(real) && (real.equals(path) || seen.add(real))) {
                    open.addAll(links(real));
                }
            }
        } catch (IOException | RuntimeException e) {
            result.addAll(directories);
        }
        return result;
    }

    private static boolean overlap(Path one, Path other) {
        return one.startsWith(other) || other.startsWith(one);
    }

    /** Also for a file that does not exist: the place where it would be. */
    private static Path real(Path path) throws IOException {
        for (Path there = path; there != null; there = there.getParent()) {
            if (Files.exists(there, LinkOption.NOFOLLOW_LINKS)) {
                return there.toRealPath().resolve(there.relativize(path));
            }
        }
        return path;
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
