package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** The shard of this JVM. A reader sees the old or the new content, never a part. */
final class ShardFile {

    private static final int ATTEMPTS = 20;

    private final Path directory;
    private final long pid;
    private Path file;

    ShardFile(Path directory, long pid) {
        this.directory = directory;
        this.pid = pid;
    }

    void write(String content) throws IOException {
        if (file == null) {
            file = reserve();
        }
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, content);
        for (int attempt = 1;; attempt++) {
            try {
                move(temporary);
                return;
            } catch (FileSystemException e) {
                // On Windows, a virus scanner or an indexer can hold the old file for a moment.
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                pause();
            }
        }
    }

    /**
     * After a failed write: an empty file fails the merge, whatever an earlier write left behind.
     *
     * @return a note for the build, or null
     */
    String invalidate() {
        try {
            if (file != null) {
                Files.write(file, new byte[0]);
            }
            return null;
        } catch (IOException e) {
            return "Test Gate: the shard could not be invalidated: " + Failures.text(e);
        }
    }

    /** The operating system reuses process ids, so the name alone does not make the file ours. */
    private Path reserve() throws IOException {
        Files.createDirectories(directory);
        for (int sequence = 1;; sequence++) {
            try {
                return Files.createFile(directory.resolve("worker-" + pid + "-" + sequence + ".json"));
            } catch (FileAlreadyExistsException e) {
                continue;
            }
        }
    }

    private void move(Path temporary) throws IOException {
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void pause() {
        try {
            Thread.sleep(25);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
