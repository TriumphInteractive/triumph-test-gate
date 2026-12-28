package com.triumphinteractive.testgate.core.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.stream.Stream;

/** Looks at files without following a link, so that what is checked is what lies in a directory. */
final class Unlinked {

    private Unlinked() {
    }

    /** False also if there is nothing. A junction of Windows is a directory for Java, and something else as well. */
    static boolean isDirectory(Path path) throws IOException {
        if (!exists(path)) {
            return false;
        }
        BasicFileAttributes attributes = attributes(path);
        return attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    static boolean isFile(Path path) throws IOException {
        return exists(path) && attributes(path).isRegularFile();
    }

    static boolean exists(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }

    static List<Path> list(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.sorted().toList();
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }
}
