package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.net.URL;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    Set<String> names() {
        return files.keySet();
    }

    /** Normally one file; several if test source sets of different tasks contain the same class name. */
    List<Path> files(String className) {
        return files.getOrDefault(className, List.of());
    }

    /**
     * A Groovy server page that was compiled by the running application. Grails makes its name from the absolute path of
     * the file; {@code gsp_} is the prefix of generated names.
     *
     * @param domain protection domain of the class, or {@code null}
     */
    boolean isRuntimePage(String className, ProtectionDomain domain) {
        int nested = className.indexOf('$');
        String page = nested < 0 ? className : className.substring(0, nested);
        return !files.containsKey(className) && page.indexOf('/') < 0
                && (page.startsWith("gsp_") || page.endsWith("_gsp") && isScript(domain));
    }

    /** Defined by a {@code GroovyClassLoader} from text. */
    private static boolean isScript(ProtectionDomain domain) {
        CodeSource source = domain == null ? null : domain.getCodeSource();
        URL location = source == null ? null : source.getLocation();
        return location != null && location.getProtocol().equals("file") && location.getPath().equals("/groovy/script");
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
