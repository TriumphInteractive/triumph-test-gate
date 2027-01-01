package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Fails when any product module, fixture, or build-logic directory contains a Kotlin, JavaScript, TypeScript, Python,
 * or shell file.
 */
final class LanguageChecker {

    private static final Pattern FORBIDDEN = Pattern.compile(
            "\\.(?:kt|kts|js|cjs|mjs|jsx|ts|tsx|py|sh|bash|zsh|ps1|psm1|bat|cmd)$|(?:^|/)gradlew$",
            Pattern.CASE_INSENSITIVE);

    private LanguageChecker() {
    }

    static String check(Path root) throws IOException {
        Path normalized = root.toAbsolutePath().normalize();
        SortedSet<String> paths = new TreeSet<>(GitFiles.lsFiles(normalized,
                "--cached", "--others", "--exclude-standard", "--",
                ":(glob)test-gate-*/**", ":(glob)build-logic/**"));
        Set<String> deleted = new HashSet<>(GitFiles.lsFiles(normalized,
                "--deleted", "--", ":(glob)test-gate-*/**", ":(glob)build-logic/**"));
        paths.removeAll(deleted);
        if (paths.isEmpty()) {
            throw new IllegalStateException("No files to check below test-gate-*/ or build-logic/ in "
                    + normalized + ".");
        }

        List<String> found = new ArrayList<>();
        for (String path : paths) {
            if (FORBIDDEN.matcher(path).find()) {
                found.add(path);
            }
        }
        if (!found.isEmpty()) {
            throw new IllegalStateException("Use Java, Groovy, or Gradle with the Groovy DSL instead of:\n"
                    + String.join("\n", found));
        }
        return "PASS checkLanguages: " + paths.size() + " files below test-gate-*/ and build-logic/";
    }
}
