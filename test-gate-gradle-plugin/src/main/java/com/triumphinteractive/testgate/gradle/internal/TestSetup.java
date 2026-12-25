package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;

/** What decides, apart from the code of the project, which tests a task finds and what they run against. */
public final class TestSetup {

    private TestSetup() {
    }

    /** Settings that decide what counts as a test and which tests run. */
    public static Map<String, String> discovery(Test test) {
        Map<String, String> result = new TreeMap<>();
        result.put("includes", sorted(test.getIncludes()));
        result.put("excludes", sorted(test.getExcludes()));
        result.put("filter.includePatterns", sorted(test.getFilter().getIncludePatterns()));
        result.put("filter.excludePatterns", sorted(test.getFilter().getExcludePatterns()));
        result.put("scanForTestClasses", String.valueOf(test.isScanForTestClasses()));
        result.put("enableAssertions", String.valueOf(test.getEnableAssertions()));
        if (test.getOptions() instanceof JUnitPlatformOptions options) {
            result.put("framework", "JUnit Platform");
            result.put("includeTags", sorted(options.getIncludeTags()));
            result.put("excludeTags", sorted(options.getExcludeTags()));
            result.put("includeEngines", sorted(options.getIncludeEngines()));
            result.put("excludeEngines", sorted(options.getExcludeEngines()));
        } else {
            result.put("framework", "other");
        }
        // They turn conditions, extensions, and parallel execution on and off. Other system properties can hold paths,
        // times, and secrets, so they are not compared.
        test.getSystemProperties().forEach((name, value) -> {
            if (name.startsWith("junit.")) {
                result.put("systemProperty." + name, String.valueOf(value));
            }
        });
        return result;
    }

    private static String sorted(Collection<String> values) {
        return new TreeSet<>(values).toString();
    }

    /** The class files that the task looks at, relative to their class directory and with forward slashes. */
    public static SortedSet<String> candidates(Collection<File> classesDirs, Set<File> candidates) {
        SortedSet<String> result = new TreeSet<>();
        for (File directory : classesDirs) {
            for (Path file : files(directory.toPath())) {
                if (candidates.contains(file.toFile())) {
                    result.add(relative(directory.toPath(), file));
                }
            }
        }
        result.removeIf(name -> !name.endsWith(".class"));
        return result;
    }

    /**
     * Classes in the class directories that the task does not look at. Patterns can also be closures, which have no name
     * to compare. Nested classes have entries of their own: a helper can be a candidate although its test is not.
     */
    public static SortedSet<String> excluded(Collection<File> classesDirs, Set<String> candidates) {
        SortedSet<String> result = new TreeSet<>();
        for (File directory : classesDirs) {
            for (Path file : files(directory.toPath())) {
                String name = relative(directory.toPath(), file);
                if (name.endsWith(".class") && !candidates.contains(name)) {
                    result.add(className(name));
                }
            }
        }
        return result;
    }

    static String className(String classFile) {
        return classFile.substring(0, classFile.length() - ".class".length()).replace('/', '.');
    }

    /** Name and content of each entry, in order. */
    public static List<String> classpath(Collection<File> files, Map<File, String> digests) {
        List<String> result = new ArrayList<>();
        for (File file : files) {
            if (file.exists()) {
                result.add(file.getName() + " " + digests.computeIfAbsent(file, TestSetup::digest));
            }
        }
        return result;
    }

    private static String digest(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            if (file.isDirectory()) {
                for (Path child : files(file.toPath())) {
                    digest.update((relative(file.toPath(), child) + "\n" + digest(child.toFile()) + "\n").getBytes(
                            StandardCharsets.UTF_8));
                }
            } else {
                try (InputStream in = new DigestInputStream(Files.newInputStream(file.toPath()), digest)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Path> files(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile).sorted((a, b) ->
                    relative(directory, a).compareTo(relative(directory, b))).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + directory, e);
        }
    }

    private static String relative(Path directory, Path file) {
        return directory.relativize(file).toString().replace(File.separatorChar, '/');
    }
}
