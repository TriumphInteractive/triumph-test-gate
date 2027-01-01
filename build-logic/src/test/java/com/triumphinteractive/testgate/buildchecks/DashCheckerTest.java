package com.triumphinteractive.testgate.buildchecks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DashCheckerTest {

    private static final String EN_DASH = String.valueOf((char) 0x2013);
    private static final String EM_DASH = String.valueOf((char) 0x2014);

    @TempDir
    Path temp;

    @Test
    void cleanIgnoredBinaryAndDeletedFilesPassWhileEveryProhibitedDashFailsWithPosition() throws Exception {
        git("init", "--quiet");
        Path sample = temp.resolve("sample.md");

        Files.writeString(temp.resolve(".gitignore"), "ignored.md\n", StandardCharsets.UTF_8);
        Files.writeString(temp.resolve("ignored.md"), EM_DASH, StandardCharsets.UTF_8);
        Files.write(temp.resolve("image.bin"), new byte[] {0, (byte) 0xE2, (byte) 0x80, (byte) 0x94});
        // Non-UTF-8 text bytes without a NUL byte must not crash decoding and must still allow scanning.
        Files.write(temp.resolve("latin1.txt"), new byte[] {'c', 'a', 'f', (byte) 0xE9, '\n'});

        List<String> accepted = List.of(
                "A regular hyphen - and --options, mdash without an ampersand, &amp;",
                "&#82110; and &#82120 are other characters",
                "&#x20130; and &#x2014f; are other characters",
                "/chart?a=1&mdashboard=1&ndashes=2",
                "/chart?a=1&mdash=1");
        for (String text : accepted) {
            Files.writeString(sample, text, StandardCharsets.UTF_8);
            String ok = DashChecker.check(temp);
            assertTrue(ok.startsWith("PASS checkDashes:"), ok);
        }

        // Entities are assembled so this test source passes checkDashes too.
        Map<String, String> rejected = new LinkedHashMap<>();
        rejected.put(EM_DASH, "em dash (U+2014)");
        rejected.put(EN_DASH, "en dash (U+2013)");
        rejected.put("&" + "mdash;", "HTML dash entity mdash");
        rejected.put("&" + "ndash;", "HTML dash entity ndash");
        rejected.put("&" + "#8211;", "HTML dash entity #8211");
        rejected.put("&" + "#8212;", "HTML dash entity #8212");
        rejected.put("&" + "#x2013;", "HTML dash entity #x2013");
        rejected.put("&" + "#x2014;", "HTML dash entity #x2014");
        rejected.put("&" + "#X02014;", "HTML dash entity #X02014");
        rejected.put("&" + "#8212 ", "HTML dash entity #8212");
        rejected.put("&" + "#x2014 ", "HTML dash entity #x2014");

        for (Map.Entry<String, String> entry : rejected.entrySet()) {
            for (boolean tracked : new boolean[] {false, true}) {
                Files.writeString(sample, "clean\nab" + entry.getKey() + "-", StandardCharsets.UTF_8);
                if (tracked) {
                    git("add", "sample.md");
                }
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                        () -> DashChecker.check(temp));
                assertTrue(failure.getMessage().contains("sample.md:2:3: " + entry.getValue()),
                        "Expected " + entry.getValue() + " (tracked=" + tracked + "): " + failure.getMessage());
            }
            git("rm", "--quiet", "--cached", "--force", "sample.md");
        }
        Files.deleteIfExists(sample);

        // Names that differ only by case. The index holds both even on case-insensitive file systems.
        for (String name : List.of("Case.md", "case.md")) {
            Files.writeString(temp.resolve(name), EM_DASH, StandardCharsets.UTF_8);
            String blob = git("hash-object", "-w", "--", name).trim();
            git("-c", "core.ignoreCase=false", "update-index", "--add", "--cacheinfo", "100644," + blob + "," + name);
        }
        IllegalStateException caseFailure = assertThrows(IllegalStateException.class, () -> DashChecker.check(temp));
        for (String name : List.of("Case.md", "case.md")) {
            assertTrue(caseFailure.getMessage().contains("\n" + name + ":1:1: em dash"),
                    "Skipped " + name + ": " + caseFailure.getMessage());
            git("-c", "core.ignoreCase=false", "rm", "--quiet", "--cached", "--force", "--", name);
            Files.deleteIfExists(temp.resolve(name));
        }

        // Git quotes control characters, quotation marks, and backslashes unless -z is used.
        List<String> specialNames = new ArrayList<>();
        specialNames.add("delete" + ((char) 0x7F) + ".md");
        specialNames.add("caf" + ((char) 0xE9) + " [x] 'q' $HOME.md");
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            specialNames.add("tab\t.md");
            specialNames.add("line\nbreak.md");
            specialNames.add("quote\".md");
            specialNames.add("back\\slash.md");
        }
        for (String name : specialNames) {
            Path file = temp.resolve(name);
            for (boolean tracked : new boolean[] {false, true}) {
                Files.writeString(file, EM_DASH, StandardCharsets.UTF_8);
                if (tracked) {
                    git("add", "--", ":(literal)" + name);
                }
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                        () -> DashChecker.check(temp));
                assertTrue(failure.getMessage().contains("\n" + name + ":1:1: em dash"),
                        "Skipped '" + name + "' (tracked=" + tracked + "): " + failure.getMessage());
            }
            Files.delete(file);
            String afterDelete = DashChecker.check(temp);
            assertTrue(afterDelete.startsWith("PASS checkDashes:"), afterDelete);
            git("rm", "--quiet", "--cached", "--", ":(literal)" + name);
        }
    }

    private String git(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(args.length + 5);
        command.add("git");
        command.add("-C");
        command.add(temp.toAbsolutePath().toString());
        command.add("-c");
        command.add("core.safecrlf=false");
        for (String arg : args) {
            command.add(arg);
        }
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "git " + String.join(" ", args) + " failed: " + output);
        return output;
    }
}
