package com.triumphinteractive.testgate.gradle.internal;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes and deletes the files that say what a run did. */
public final class RunFiles {

    private RunFiles() {
    }

    /** Deletes matching files directly in the directory, and nothing else: users choose report directories freely. */
    public static void deleteIn(File directory, String glob) {
        if (!directory.isDirectory()) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory.toPath(), glob)) {
            for (Path file : files) {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot delete " + glob + " in " + directory, e);
        }
    }

    public static void delete(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot delete " + file, e);
        }
    }

    /**
     * Deletes what says that a task ran, and what its tests did. The marker goes first: a marker without the file of
     * the test owners would say that a finished task lost its evidence.
     */
    public static void deleteEvidence(File marker, File owners) {
        delete(marker);
        delete(owners);
    }

    /** Writes the text of a file. */
    interface Text {

        void write(Writer out) throws IOException;
    }

    /** Writes through a file next to the target, so that nobody finds a part of it under the name of the target. */
    static void write(File file, Text text) {
        Path target = file.toPath().toAbsolutePath();
        // One task writes the file, so one name is enough, and a build that was killed leaves no more than one.
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.createDirectories(target.getParent());
            try {
                try (BufferedWriter out = Files.newBufferedWriter(temporary)) {
                    text.write(out);
                }
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }
}
