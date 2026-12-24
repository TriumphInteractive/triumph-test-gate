package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;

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
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(file -> !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)).toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        for (Path file : files) {
            // A build follows links, so the content counts and not only the target.
            digests.put((file.startsWith(root) ? root.relativize(file) : file).toString().replace('\\', '/'),
                    Files.isRegularFile(file) ? Digests.sha256(file) : "not a file");
        }
    }
}
