package com.triumphinteractive.testgate.gradle.internal;

import groovy.json.JsonOutput;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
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

    /** Environment variables from which a JVM takes options, in the environment of a test task. */
    public static final List<String> JVM_OPTION_VARIABLES = JunitProperties.VARIABLES;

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
        // They turn conditions, extensions, and parallel execution on and off. Other system properties and arguments
        // can hold paths, times, and secrets, so they are neither compared nor stored.
        JunitProperties.of(test).forEach((name, value) -> result.put("systemProperty." + name, value));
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
