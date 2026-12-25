package com.triumphinteractive.testgate.core.graph;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Lists files with the attributes that their directory brings, which saves one call of the file system per file. */
final class FileTrees {

    private FileTrees() {
    }

    /** The wanted regular files below {@code dir}, also where a link leads to one. In the order of the file system. */
    static List<Path> regularFiles(Path dir, Predicate<Path> wanted) throws IOException {
        try (Stream<Path> found = Files.find(dir, Integer.MAX_VALUE, (file, attributes) -> wanted.test(file)
                && (attributes.isRegularFile() || attributes.isSymbolicLink() && Files.isRegularFile(file)))) {
            return found.toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }
}
