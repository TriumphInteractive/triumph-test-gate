package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JUnit XML of one test task, kept apart from that of every other task. Gradle lets several tasks write their
 * reports into one directory, and a task that runs later then replaces the report of a class that failed with its own.
 * So the reports that the gate reads are copies in a directory of the gate, made directly after the tests of the task:
 * exactly the files that those tests wrote, which are the ones that were not there before or are different now.
 */
final class OwnReports {

    static final String REPORTS = "TEST-*.xml";

    private OwnReports() {
    }

    /** The reports in a directory, each with what tells whether it is written again: size, time, and content. */
    static Map<String, String> state(File directory) {
        Map<String, String> result = new TreeMap<>();
        if (!directory.isDirectory()) {
            return result;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory.toPath(), REPORTS)) {
            for (Path file : files) {
                byte[] content = Files.readAllBytes(file);
                result.put(file.getFileName().toString(), content.length + " " + Files.getLastModifiedTime(file) + " "
                        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the test reports in " + directory, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return result;
    }

    /**
     * @param before what {@link #state} gave directly before the tests
     * @param target directory of the gate for this task; it then has the reports of this run and nothing else
     */
    static void keep(File directory, Map<String, String> before, File target) {
        try {
            Files.createDirectories(target.toPath());
            RunFiles.deleteIn(target, "*");
            for (Map.Entry<String, String> report : state(directory).entrySet()) {
                if (!report.getValue().equals(before.get(report.getKey()))) {
                    Files.copy(directory.toPath().resolve(report.getKey()), target.toPath().resolve(report.getKey()),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot copy the test reports of " + directory + " to " + target, e);
        }
    }
}
