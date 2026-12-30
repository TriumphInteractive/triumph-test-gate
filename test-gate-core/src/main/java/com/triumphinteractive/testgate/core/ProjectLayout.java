package com.triumphinteractive.testgate.core;

import java.nio.file.Path;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Where the parts of the analyzed project are. All paths are absolute.
 *
 * @param repoRoot         top level of the Git repository
 * @param projectDir       directory of the Gradle project
 * @param mainClassDirs    compiled production classes, including precompiled views
 * @param testClassDirs    test task path to the compiled test classes that the task runs
 * @param mainSourceDirs   production source directories of all JVM languages
 * @param testSourceDirs   test source directories of all JVM languages
 * @param mainResourceDirs production resource directories
 * @param testResourceDirs test resource directories
 * @param adapters         enabled adapters: {@code spring-boot}, {@code grails}
 * @param dependencyClassDirs those of {@code mainClassDirs} that belong to other projects of the build
 */
public record ProjectLayout(
        Path repoRoot,
        Path projectDir,
        List<Path> mainClassDirs,
        SortedMap<String, List<Path>> testClassDirs,
        List<Path> mainSourceDirs,
        List<Path> testSourceDirs,
        List<Path> mainResourceDirs,
        List<Path> testResourceDirs,
        SortedSet<String> adapters,
        List<Path> dependencyClassDirs) {

    /** A project that uses no other one of its build. */
    public ProjectLayout(Path repoRoot, Path projectDir, List<Path> mainClassDirs,
            SortedMap<String, List<Path>> testClassDirs, List<Path> mainSourceDirs, List<Path> testSourceDirs,
            List<Path> mainResourceDirs, List<Path> testResourceDirs, SortedSet<String> adapters) {
        this(repoRoot, projectDir, mainClassDirs, testClassDirs, mainSourceDirs, testSourceDirs, mainResourceDirs,
                testResourceDirs, adapters, List.of());
    }
}
