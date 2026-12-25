package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.IntStream;

/** Digest of all files below the source and resource directories. It ties a graph to the sources it was built from. */
public final class SourcesDigest {

    private SourcesDigest() {
    }

    public static String of(ProjectLayout layout) throws IOException {
        Path root = layout.repoRoot().toAbsolutePath().normalize();
        SortedMap<String, String> digests = new TreeMap<>();
        for (List<Path> dirs : List.of(layout.mainSourceDirs(), layout.testSourceDirs(), layout.mainResourceDirs(),
                layout.testResourceDirs())) {
            for (Path dir : dirs) {
                add(root, dir.toAbsolutePath().normalize(), digests);
            }
        }
        return Digests.sha256(CanonicalJson.write(digests));
    }

    private static void add(Path root, Path dir, SortedMap<String, String> digests) throws IOException {
        if (Files.notExists(dir)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        List<Boolean> regular = new ArrayList<>();
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                files.add(file);
                // A build follows links, so the content counts and not only the target.
                regular.add(attributes.isRegularFile() || attributes.isSymbolicLink() && Files.isRegularFile(file));
                return FileVisitResult.CONTINUE;
            }
        });
        String[] contents = new String[files.size()];
        try {
            // Most of the time is spent on opening the files, which several threads do faster than one.
            IntStream.range(0, contents.length).parallel().forEach(i -> {
                try {
                    contents[i] = regular.get(i) ? Digests.sha256(files.get(i)) : "not a file";
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        for (int i = 0; i < contents.length; i++) {
            Path file = files.get(i);
            digests.put((file.startsWith(root) ? root.relativize(file) : file).toString().replace('\\', '/'), contents[i]);
        }
    }
}
