package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The class files of the project, by internal class name. */
final class ProjectClasses {

    private static final String EXTENSION = ".class";

    private final Map<String, List<Path>> files = new HashMap<>();

    /** @param directories class directories; one that does not exist has no classes */
    ProjectClasses(List<Path> directories) throws IOException {
        for (Path directory : directories) {
            if (Files.isDirectory(directory)) {
                add(directory.toRealPath());
            }
        }
    }

    /** Reads the file named by {@code testgate.classes}. */
    static ProjectClasses read(Path list) throws IOException {
        List<Path> directories = new ArrayList<>();
        for (String line : Files.readAllLines(list)) {
            if (!line.isBlank()) {
                directories.add(Path.of(line.strip()));
            }
        }
        return new ProjectClasses(directories);
    }

    /** Normally one file; several if test source sets of different tasks contain the same class name. */
    List<Path> files(String className) {
        return files.getOrDefault(className, List.of());
    }

    /** A Groovy server page that was compiled by the running application. It has no class file. */
    boolean isRuntimePage(String className) {
        return className.startsWith("gsp_", className.lastIndexOf('/') + 1) && !files.containsKey(className);
    }

    private void add(Path directory) throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String name = directory.relativize(file).toString().replace('\\', '/');
                if (name.endsWith(EXTENSION)) {
                    files.computeIfAbsent(name.substring(0, name.length() - EXTENSION.length()),
                            key -> new ArrayList<>(1)).add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
