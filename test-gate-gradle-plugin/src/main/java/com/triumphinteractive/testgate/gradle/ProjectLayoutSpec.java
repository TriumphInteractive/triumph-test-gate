package com.triumphinteractive.testgate.gradle;

import com.triumphinteractive.testgate.gradle.internal.Json;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

/** Where the parts of the gated project are, and those of the projects that its test tasks use. */
public abstract class ProjectLayoutSpec {

    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getMainClassesDirs();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getMainSourceDirs();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getTestSourceDirs();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getMainResourceDirs();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getTestResourceDirs();

    /** Those of the main class directories that are of other projects. */
    @Internal
    public abstract ConfigurableFileCollection getDependencyClassesDirs();

    /** {@code grails-app} of each project. The subdirectories are listed when a task runs. */
    @Internal
    public abstract ConfigurableFileCollection getGrailsAppDirectories();

    @Nested
    public abstract ListProperty<TestTaskSpec> getTestTasks();

    @Input
    public abstract SetProperty<String> getAdapters();

    Map<String, Object> toJson() {
        File projectDir = getProjectDirectory().get().getAsFile();
        List<TestTaskSpec> tests = getTestTasks().get();
        if (tests.isEmpty()) {
            throw new GradleException("The test gate has no Test task to control. "
                    + "Apply a JVM language plugin and check testGate.testTasks.");
        }
        List<String> mainSources = paths(getMainSourceDirs().getFiles());
        List<String> mainResources = paths(getMainResourceDirs().getFiles());
        addGrailsDirectories(mainSources, mainResources);

        Map<String, Object> testClassDirs = new TreeMap<>();
        for (TestTaskSpec test : tests) {
            testClassDirs.put(test.getPath().get(), existing(test.getClassesDirs().getFiles()));
        }
        Map<String, Object> json = new TreeMap<>();
        json.put("repoRoot", Json.path(repositoryRoot(projectDir)));
        json.put("projectDir", Json.path(projectDir));
        json.put("mainClassDirs", existing(getMainClassesDirs().getFiles()));
        List<String> ofDependencies = existing(getDependencyClassesDirs().getFiles());
        if (!ofDependencies.isEmpty()) {
            json.put("dependencyClassDirs", ofDependencies);
        }
        json.put("testClassDirs", testClassDirs);
        json.put("mainSourceDirs", mainSources);
        json.put("testSourceDirs", paths(getTestSourceDirs().getFiles()));
        json.put("mainResourceDirs", mainResources);
        json.put("testResourceDirs", paths(getTestResourceDirs().getFiles()));
        json.put("adapters", new ArrayList<>(new TreeSet<>(getAdapters().get())));
        return json;
    }

    // Grails puts most of grails-app into its source sets, but not views, assets, and migrations.
    private void addGrailsDirectories(List<String> sources, List<String> resources) {
        for (File grailsApp : getGrailsAppDirectories()) {
            File[] directories = grailsApp.listFiles(File::isDirectory);
            if (directories == null) {
                continue;
            }
            for (String directory : paths(List.of(directories))) {
                if (!sources.contains(directory) && !resources.contains(directory)) {
                    resources.add(directory);
                }
            }
        }
        resources.sort(null);
    }

    private static List<String> existing(Collection<File> directories) {
        return paths(directories.stream().filter(File::isDirectory).toList());
    }

    // Source directories that do not exist stay in: deleted files may have been in them.
    private static List<String> paths(Collection<File> directories) {
        return new ArrayList<>(new TreeSet<>(directories.stream().map(Json::path).toList()));
    }

    private static File repositoryRoot(File projectDir) {
        for (File directory = projectDir; directory != null; directory = directory.getParentFile()) {
            // A file instead of a directory in linked worktrees and submodules.
            if (new File(directory, ".git").exists()) {
                return directory;
            }
        }
        throw new GradleException("The test gate needs a Git repository, but " + projectDir + " is not in one.");
    }
}
