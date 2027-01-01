package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fails when any tracked or unignored file in the repository contains an em dash, an en dash, or an HTML entity for
 * one. Files with a NUL byte in the first 8000 bytes are treated as binary (matching Git) and skipped.
 */
final class DashChecker {

    private static final int BINARY_PROBE_BYTES = 8000;
    private static final String EN_DASH = String.valueOf((char) 0x2013);
    private static final String EM_DASH = String.valueOf((char) 0x2014);
    // Named HTML entities require a semicolon; numeric entities end where their digits end.
    private static final Pattern PROHIBITED = Pattern.compile(
            "\\u2013|\\u2014|&(?:[mn]dash;|#0*821[12](?![0-9]);?|#x0*201[34](?![0-9a-f]);?)",
            Pattern.CASE_INSENSITIVE);

    private DashChecker() {
    }

    static String check(Path root) throws IOException {
        Path normalized = root.toAbsolutePath().normalize();
        SortedSet<String> paths = new TreeSet<>(
                GitFiles.lsFiles(normalized, "--cached", "--others", "--exclude-standard"));
        if (paths.isEmpty()) {
            throw new IllegalStateException("No files to check in " + normalized + ".");
        }
        Set<String> deleted = new HashSet<>(GitFiles.lsFiles(normalized, "--deleted"));

        int scanned = 0;
        List<String> found = new ArrayList<>();
        for (String path : paths) {
            Path file = normalized.resolve(path);
            if (deleted.contains(path)
                    || Files.isSymbolicLink(file)
                    || Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Cannot find a file that git lists: " + path);
            }
            if (isBinaryPrefix(file)) {
                continue;
            }
            scanned++;
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (!PROHIBITED.matcher(text).find()) {
                continue;
            }
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                Matcher matcher = PROHIBITED.matcher(lines[i]);
                while (matcher.find()) {
                    String value = matcher.group();
                    String name;
                    if (EN_DASH.equals(value)) {
                        name = "en dash (U+2013)";
                    } else if (EM_DASH.equals(value)) {
                        name = "em dash (U+2014)";
                    } else {
                        name = "HTML dash entity " + trimEntity(value);
                    }
                    found.add(path + ":" + (i + 1) + ":" + (matcher.start() + 1) + ": " + name);
                }
            }
        }
        if (!found.isEmpty()) {
            throw new IllegalStateException("Use a regular hyphen, colon, comma, or parentheses instead of:\n"
                    + String.join("\n", found));
        }
        return "PASS checkDashes: " + scanned + " text files contain no em dash, en dash, or HTML dash entity";
    }

    private static boolean isBinaryPrefix(Path file) throws IOException {
        byte[] buffer = new byte[BINARY_PROBE_BYTES];
        int total = 0;
        try (InputStream stream = Files.newInputStream(file)) {
            while (total < buffer.length) {
                int read = stream.read(buffer, total, buffer.length - total);
                if (read < 0) {
                    break;
                }
                for (int i = total; i < total + read; i++) {
                    if (buffer[i] == 0) {
                        return true;
                    }
                }
                total += read;
            }
        }
        return false;
    }

    private static String trimEntity(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && (value.charAt(start) == '&' || value.charAt(start) == ';')) {
            start++;
        }
        while (end > start && (value.charAt(end - 1) == '&' || value.charAt(end - 1) == ';')) {
            end--;
        }
        return value.substring(start, end);
    }
}
