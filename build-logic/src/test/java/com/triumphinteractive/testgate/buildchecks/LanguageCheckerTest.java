package com.triumphinteractive.testgate.buildchecks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LanguageCheckerTest {

    @TempDir
    Path temp;

    @Test
    void allowedFilesPassAndForbiddenFilesInsideModulesAndBuildLogicFail() throws Exception {
        Process init = new ProcessBuilder("git", "-C", temp.toAbsolutePath().toString(), "init", "--quiet")
                .redirectErrorStream(true)
                .start();
        String initOut = new String(init.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, init.waitFor(), initOut);

        IllegalStateException emptyFailure = assertThrows(IllegalStateException.class,
                () -> LanguageChecker.check(temp));
        assertTrue(emptyFailure.getMessage().contains("No files to check"), emptyFailure.getMessage());

        List<String> allowed = List.of(
                "test-gate-core/src/A.java",
                "test-gate-core/src/ASpec.groovy",
                "test-gate-core/build.gradle",
                "test-gate-fixtures/app/a.gsp",
                "build-logic/src/main/java/A.java",
                "build-logic/build.gradle",
                "docs-site/local-worktree.cjs",
                "gradlew.bat");
        for (String relative : allowed) {
            create(relative);
        }
        String ok = LanguageChecker.check(temp);
        assertTrue(ok.startsWith("PASS checkLanguages:"), ok);

        List<String> forbidden = List.of(
                "test-gate-core/src/main/kotlin/A.kt",
                "test-gate-core/build.gradle.kts",
                "test-gate-fixtures/app/a.js",
                "test-gate-fixtures/a.py",
                "test-gate-runtime/run.sh",
                "test-gate-fixtures/app/gradlew",
                "build-logic/check.ps1",
                "build-logic/build.gradle.kts");
        for (String relative : forbidden) {
            Path file = create(relative);
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> LanguageChecker.check(temp));
            assertTrue(failure.getMessage().contains("\n" + relative),
                    "Did not reject " + relative + ": " + failure.getMessage());
            Files.delete(file);
        }
    }

    private Path create(String relative) throws IOException {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "", StandardCharsets.UTF_8);
        return file;
    }
}
