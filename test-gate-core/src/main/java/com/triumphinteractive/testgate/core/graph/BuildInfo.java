package com.triumphinteractive.testgate.core.graph;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * The file {@code META-INF/build-info.properties}, which {@code springBoot { buildInfo() }} writes into a resource
 * directory with the time of each build. That time is the one part of a file that the inventory leaves out: with
 * it, no two builds would have the same resources.
 */
final class BuildInfo {

    private static final String DIRECTORY = "META-INF";
    private static final String NAME = "build-info.properties";
    private static final String TIME = "build.time=";
    /** In bytes. The writers produce a few hundred. */
    static final int MAX_SIZE = 1 << 16;
    /** The comment with the date that {@link java.util.Properties#store} writes: what {@code Date.toString} returns. */
    private static final Pattern DATE = Pattern.compile(
            "#[A-Z][a-z]{2} [A-Z][a-z]{2} \\d{2} \\d{2}:\\d{2}:\\d{2} \\S+ \\d{4,}");

    // A physical line of Properties.store has only complete escapes and never continues on the next line.
    private static final Pattern WRITER_LINE = Pattern.compile(
            "(?:[^\\\\\\r\\n]++|\\\\(?:[\\\\tnrf :=#!]|u[0-9a-fA-F]{4}))*+");

    private BuildInfo() {
    }

    /** By the names as they are spelled, on every system. */
    static boolean is(Path file) {
        Path directory = file.getParent();
        return directory != null && directory.getFileName() != null
                && file.getFileName().toString().equals(NAME) && directory.getFileName().toString().equals(DIRECTORY);
    }

    /**
     * Keep the key and its position. Reject the whole file on an ambiguous logical line.
     *
     * <p>A writer ends every line as its system does, so the same file has other bytes on Windows than on Linux, and
     * Git, which ignores the file, converts nothing. A file with one line ending throughout therefore counts with
     * line feeds.
     */
    static byte[] withoutTime(byte[] content) {
        String text = new String(content, StandardCharsets.ISO_8859_1);
        String ending = text.contains("\r\n") ? "\r\n" : "\n";
        if (!text.endsWith(ending)) {
            return content;
        }
        StringBuilder kept = new StringBuilder();
        boolean found = false;
        for (String line : text.substring(0, text.length() - ending.length()).split(ending, -1)) {
            if (!WRITER_LINE.matcher(line).matches()) {
                return content;
            }
            if (line.startsWith(TIME)) {
                if (found || !writerTime(line.substring(TIME.length()))) {
                    return content;
                }
                found = true;
                kept.append(TIME).append("1970-01-01T00\\:00\\:00Z\n");
            } else if (!DATE.matcher(line).matches()) {
                kept.append(line).append('\n');
            }
        }
        return kept.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean writerTime(String value) {
        try {
            Instant time = Instant.parse(value.replace("\\:", ":"));
            return time.toString().replace(":", "\\:").equals(value);
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
