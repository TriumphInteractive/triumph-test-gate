package com.triumphinteractive.testgate.core.graph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Finds the source file of a class by file name and package statement. The directory is not used: javac, Groovy, and
 * Kotlin all accept files in a directory that does not match the package.
 */
final class SourceIndex {

    private static final Set<String> EXTENSIONS = Set.of("java", "groovy", "kt");

    private final Map<String, SortedSet<Path>> byName = new HashMap<>();
    private final Map<Path, String> packages = new HashMap<>();

    SourceIndex(List<Path> sourceDirs) throws IOException {
        for (Path dir : sourceDirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir.toAbsolutePath().normalize())) {
                files.filter(Files::isRegularFile)
                        .filter(file -> EXTENSIONS.contains(extension(file.getFileName().toString())))
                        .forEach(file -> byName
                                .computeIfAbsent(file.getFileName().toString(), key -> new TreeSet<>())
                                .add(file));
            }
        }
    }

    /**
     * @param sourceName {@code SourceFile} attribute, may be {@code null}
     * @return {@code null} if there is no such file or more than one
     */
    Path find(String internalName, String sourceName) throws IOException {
        SortedSet<Path> found = findAll(internalName, sourceName);
        return found.size() == 1 ? found.first() : null;
    }

    SortedSet<Path> findAll(String internalName, String sourceName) throws IOException {
        int slash = internalName.lastIndexOf('/');
        String packageName = slash < 0 ? "" : internalName.substring(0, slash).replace('/', '.');
        SortedSet<Path> found = new TreeSet<>();
        for (Path file : byName.getOrDefault(sourceName, new TreeSet<>())) {
            if (packageOf(file).equals(packageName)) {
                found.add(file);
            }
        }
        return found;
    }

    private String packageOf(Path file) throws IOException {
        String known = packages.get(file);
        if (known == null) {
            // Decoding replaces malformed input. In a comment it does not matter; in a package name nothing matches.
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            known = new Header(text, extension(file.getFileName().toString()).equals("kt")).packageName();
            packages.put(file, known);
        }
        return known;
    }

    private static String extension(String fileName) {
        return fileName.substring(fileName.lastIndexOf('.') + 1);
    }

    /** Reads up to the package statement: a script header, comments, and annotations can come before it. */
    private static final class Header {

        private final String text;
        private final boolean nestedComments;
        private int at;

        Header(String text, boolean nestedComments) {
            this.text = text;
            this.nestedComments = nestedComments;
        }

        String packageName() {
            if (text.startsWith("\uFEFF")) {
                at++;
            }
            if (text.startsWith("#!", at)) {
                skipLine();
            }
            while (true) {
                skipSpace();
                if (at < text.length() && text.charAt(at) == '@') {
                    skipAnnotation();
                } else if (!word().equals("package")) {
                    return "";
                } else {
                    return name();
                }
            }
        }

        private String name() {
            StringBuilder name = new StringBuilder();
            while (true) {
                skipSpace();
                name.append(word());
                int end = at;
                skipSpace();
                if (at >= text.length() || text.charAt(at) != '.') {
                    at = end;
                    return name.toString();
                }
                at++;
                name.append('.');
            }
        }

        private String word() {
            if (at < text.length() && text.charAt(at) == '`') {
                int end = text.indexOf('`', at + 1);
                String quoted = text.substring(at + 1, end < 0 ? text.length() : end);
                at = end < 0 ? text.length() : end + 1;
                return quoted;
            }
            int start = at;
            while (at < text.length() && Character.isJavaIdentifierPart(text.charAt(at))) {
                at++;
            }
            return text.substring(start, at);
        }

        private void skipAnnotation() {
            at++;
            name();
            if (at < text.length() && text.charAt(at) == ':') {
                at++;
                name();
            }
            int end = at;
            skipSpace();
            if (at >= text.length() || (text.charAt(at) != '(' && text.charAt(at) != '[')) {
                at = end;
                return;
            }
            int depth = 0;
            while (at < text.length()) {
                char c = text.charAt(at);
                if (c == '"' || c == '\'') {
                    skipString(c);
                } else if (text.startsWith("//", at) || text.startsWith("/*", at)) {
                    skipSpace();
                } else {
                    at++;
                    if (c == '(' || c == '[') {
                        depth++;
                    } else if ((c == ')' || c == ']') && --depth == 0) {
                        return;
                    }
                }
            }
        }

        private void skipString(char quote) {
            String triple = String.valueOf(quote).repeat(3);
            String end = text.startsWith(triple, at) ? triple : String.valueOf(quote);
            at += end.length();
            while (at < text.length() && !text.startsWith(end, at)) {
                at += text.charAt(at) == '\\' ? 2 : 1;
            }
            at += end.length();
        }

        private void skipSpace() {
            while (at < text.length()) {
                if (Character.isWhitespace(text.charAt(at))) {
                    at++;
                } else if (text.startsWith("//", at)) {
                    skipLine();
                } else if (text.startsWith("/*", at)) {
                    skipComment();
                } else {
                    return;
                }
            }
        }

        private void skipLine() {
            while (at < text.length() && text.charAt(at) != '\n' && text.charAt(at) != '\r') {
                at++;
            }
        }

        private void skipComment() {
            int depth = 0;
            do {
                if (text.startsWith("/*", at) && (depth == 0 || nestedComments)) {
                    depth++;
                    at += 2;
                } else if (text.startsWith("*/", at)) {
                    depth--;
                    at += 2;
                } else {
                    at++;
                }
            } while (depth > 0 && at < text.length());
        }
    }
}
