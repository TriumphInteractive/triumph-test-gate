package com.triumphinteractive.testgate.gradle.internal;

import groovy.json.JsonOutput;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;

/** What decides, apart from the code of the project, which tests a task finds and what they run against. */
public final class TestSetup {

    private static final String CLASS = ".class";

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

    /**
     * As a JSON array. The engine compares the settings as text, and a plain list would make two patterns look like
     * one pattern with a comma in it.
     */
    private static String sorted(Collection<String> values) {
        return JsonOutput.toJson(new ArrayList<>(new TreeSet<>(values)));
    }

    /** The class files in the class directories, relative to their directory and with forward slashes. */
    public static SortedSet<String> classFiles(Collection<File> classesDirs) {
        return classFiles(classesDirs, null);
    }

    /** Those of the class files that the task looks at. A pattern can be a closure, so only the files tell. */
    public static SortedSet<String> candidates(Collection<File> classesDirs, Set<File> candidates) {
        return classFiles(classesDirs, candidates);
    }

    private static SortedSet<String> classFiles(Collection<File> classesDirs, Set<File> only) {
        SortedSet<String> result = new TreeSet<>();
        for (File directory : classesDirs) {
            files(directory.toPath()).forEach((name, file) -> {
                if (name.endsWith(CLASS) && (only == null || only.contains(file.toFile()))) {
                    result.add(name);
                }
            });
        }
        return result;
    }

    /**
     * The classes that the task does not look at. Nested classes have entries of their own: a helper can be a candidate
     * although its test is not.
     */
    public static SortedSet<String> excluded(Set<String> classFiles, Set<String> candidates) {
        SortedSet<String> result = new TreeSet<>();
        for (String name : classFiles) {
            if (!candidates.contains(name)) {
                result.add(className(name));
            }
        }
        return result;
    }

    static String className(String classFile) {
        return classFile.substring(0, classFile.length() - CLASS.length()).replace('/', '.');
    }

    /**
     * Each entry that exists, in order, to its name and content.
     *
     * @param digests entries that are known already; a digest reads the whole file
     */
    public static Map<File, String> classpath(Iterable<File> files, Map<File, String> digests) {
        Map<File, String> result = new LinkedHashMap<>();
        for (File file : files) {
            if (file.exists()) {
                result.put(file, digests.computeIfAbsent(file, entry -> entry.getName() + " " + digest(entry)));
            }
        }
        return result;
    }

    private static String digest(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            if (file.isDirectory()) {
                for (Map.Entry<String, Path> child : files(file.toPath()).entrySet()) {
                    digest.update((child.getKey() + "\n" + digest(child.getValue().toFile()) + "\n").getBytes(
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

    /** The files below a directory by their relative path with forward slashes. */
    static SortedMap<String, Path> files(Path directory) {
        SortedMap<String, Path> result = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            files.filter(Files::isRegularFile).forEach(file ->
                    result.put(directory.relativize(file).toString().replace(File.separatorChar, '/'), file));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + directory, e);
        }
        return result;
    }
}
