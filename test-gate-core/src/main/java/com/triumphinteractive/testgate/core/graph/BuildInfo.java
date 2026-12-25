package com.triumphinteractive.testgate.core.graph;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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

    private BuildInfo() {
    }

    /** By the names as they are spelled, on every system. */
    static boolean is(Path file) {
        Path directory = file.getParent();
        return directory != null && directory.getFileName() != null
                && file.getFileName().toString().equals(NAME) && directory.getFileName().toString().equals(DIRECTORY);
    }

    /**
     * @return the bytes without each line that begins with {@code build.time=} or is the date comment. A line after
     *         one that ends with a backslash stays: it can be the rest of another entry
     */
    static byte[] withoutTime(byte[] content) {
        ByteArrayOutputStream kept = new ByteArrayOutputStream(content.length);
        boolean continued = false;
        for (int start = 0; start < content.length;) {
            int end = start;
            while (end < content.length && content[end] != '\n') {
                end++;
            }
            int next = Math.min(end + 1, content.length);
            String line = new String(content, start, end - start, StandardCharsets.ISO_8859_1);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (continued || !line.startsWith(TIME) && !DATE.matcher(line).matches()) {
                kept.write(content, start, next - start);
            }
            continued = line.endsWith("\\");
            start = next;
        }
        return kept.toByteArray();
    }
}
