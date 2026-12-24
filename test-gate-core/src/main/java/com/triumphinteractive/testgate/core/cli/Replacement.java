package com.triumphinteractive.testgate.core.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;

/** Replaces several files that belong together: all of them, or none if one cannot be replaced. */
final class Replacement {

    private Replacement() {
    }

    /** @param contents file to replace to the file with its new content, which is moved */
    static void replaceAll(SequencedMap<Path, Path> contents) throws IOException {
        Map<Path, byte[]> replaced = new LinkedHashMap<>();
        try {
            for (Map.Entry<Path, Path> content : contents.entrySet()) {
                Path file = content.getKey();
                byte[] before = Files.exists(file) ? Files.readAllBytes(file) : null;
                Files.createDirectories(file.getParent());
                Files.move(content.getValue(), file, StandardCopyOption.REPLACE_EXISTING);
                replaced.put(file, before);
            }
        } catch (IOException e) {
            for (Map.Entry<Path, byte[]> file : replaced.entrySet()) {
                try {
                    if (file.getValue() == null) {
                        Files.delete(file.getKey());
                    } else {
                        Files.write(file.getKey(), file.getValue());
                    }
                } catch (IOException second) {
                    e.addSuppressed(second);
                }
            }
            throw e;
        }
    }
}
