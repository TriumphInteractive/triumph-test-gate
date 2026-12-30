package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.SourceDirectorySet;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.bundling.AbstractArchiveTask;
import org.gradle.api.tasks.compile.AbstractCompile;
import org.gradle.api.tasks.testing.Test;

/** Finds class, source, and resource directories. Use only while Gradle configures the build. */
public final class SourceLayout {

    private static final String TEST_FIXTURES = "testFixtures";
    private static final String GRAILS_VIEW_PACKAGE = "org.grails.gradle.plugin.views.";

    private final Project project;
    private final Set<String> mainNames;
    private final Supplier<List<Test>> testTasks;
    private final Supplier<Boolean> grails;

    /** @param grails whether the project is a Grails project for the test gate */
    public SourceLayout(Project project, Supplier<List<Test>> testTasks, Supplier<Boolean> grails) {
        // Test fixtures contain no tests, but tests depend on them.
        this(project, Set.of(SourceSet.MAIN_SOURCE_SET_NAME, TEST_FIXTURES), testTasks, grails);
    }

    /** @param mainNames names of the source sets with code that is tested */
    public SourceLayout(Project project, Set<String> mainNames, Supplier<List<Test>> testTasks,
            Supplier<Boolean> grails) {
        this.project = project;
        this.mainNames = mainNames;
        this.testTasks = testTasks;
        this.grails = grails;
    }

    public List<Object> mainClassesDirs() {
        List<Object> result = new ArrayList<>();
        for (SourceSet sourceSet : mainSourceSets()) {
            result.add(sourceSet.getOutput().getClassesDirs());
        }
        result.addAll(viewClassesDirs());
        return result;
    }

    private List<Object> viewClassesDirs() {
        List<Object> result = new ArrayList<>();
        // Precompiled Grails views are not part of any source set. Their compilers are found by name, so that no
        // other compile task of the project is created for this: compileGroovyPages, compileWebappGroovyPages, and
        // one for each kind of view, such as compileGsonViews.
        if (grails.get()) {
            for (String name : new TreeSet<>(project.getTasks().withType(AbstractCompile.class).getNames())) {
                if (name.startsWith("compile") && (name.endsWith("GroovyPages") || name.endsWith("Views"))
                        && project.getTasks().getByName(name) instanceof AbstractCompile task
                        && isGrailsViewCompiler(task.getClass())) {
                    result.add(project.files(task.getDestinationDirectory()).builtBy(task));
                }
            }
        }
        return result;
    }

    public Set<File> mainSourceDirs() {
        return sourceDirs(mainSourceSets());
    }

    public Set<File> testSourceDirs() {
        return sourceDirs(testSourceSets());
    }

    public Set<File> mainResourceDirs() {
        return resourceDirs(mainSourceSets());
    }

    public Set<File> testResourceDirs() {
        return resourceDirs(testSourceSets());
    }

    public List<SourceSet> mainSourceSets() {
        List<SourceSet> result = new ArrayList<>();
        for (SourceSet sourceSet : sourceSets(project)) {
            if (mainNames.contains(sourceSet.getName())) {
                result.add(sourceSet);
            }
        }
        return result;
    }

    public List<SourceSet> sourceSetsWithTests() {
        List<SourceSet> result = mainSourceSets();
        result.addAll(testSourceSets());
        return result;
    }

    // A source set is a test source set if a controlled task runs its classes. Files of other source sets are not
    // mapped, so the engine escalates when they change.
    private List<SourceSet> testSourceSets() {
        Set<File> testClasses = new TreeSet<>();
        for (Test task : testTasks.get()) {
            testClasses.addAll(task.getTestClassesDirs().getFiles());
        }
        List<SourceSet> main = mainSourceSets();
        List<SourceSet> result = new ArrayList<>();
        for (SourceSet sourceSet : sourceSets(project)) {
            if (!main.contains(sourceSet)
                    && sourceSet.getOutput().getClassesDirs().getFiles().stream().anyMatch(testClasses::contains)) {
                result.add(sourceSet);
            }
        }
        return result;
    }

    // A task that changes class files after the compiler hangs there. The resources do, too.
    public List<Task> classesTasks() {
        return sourceSetsWithTests().stream()
                .map(sourceSet -> project.getTasks().findByName(sourceSet.getClassesTaskName()))
                .filter(Objects::nonNull).toList();
    }

    /**
     * The class and resource directories that the graph and the recorder know about, each with its name. The
     * name stands for the directory on a class path, so two directories must not have one name: the order of
     * the two could change without a trace.
     *
     * @param classesDirs all class directories, also those that are of no source set
     */
    public Map<File, String> outputDirs(List<Object> classesDirs) {
        Map<File, String> result = new HashMap<>();
        for (SourceSet sourceSet : sourceSetsWithTests()) {
            for (File classes : sourceSet.getOutput().getClassesDirs().getFiles()) {
                result.putIfAbsent(classes, name(classes, sourceSet.getName() + ":classes:"));
            }
            File resources = sourceSet.getOutput().getResourcesDir();
            if (resources != null) {
                result.putIfAbsent(resources, name(resources, sourceSet.getName() + ":resources:"));
            }
        }
        // Class directories of a test task that are of no source set, and compiled views.
        for (File directory : project.files(classesDirs).getFiles()) {
            result.putIfAbsent(directory, name(directory, ""));
        }
        Map<String, File> byName = new HashMap<>();
        new TreeMap<>(result).forEach((directory, name) -> {
            File other = byName.put(name, directory);
            if (other != null) {
                throw new GradleException("The test gate cannot tell " + other + " and " + directory + " apart on "
                        + "a class path: both are outside of " + project + " and would be called '" + name
                        + "'. Put the classes and resources of the project below its directory, or give the two "
                        + "directories different names.");
            }
        });
        return result;
    }

    /**
     * The same on every machine, wherever the project and its build directory are.
     *
     * @param role source set and kind of a directory, which tell directories outside of the project apart
     */
    private String name(File directory, String role) {
        Path path = directory.toPath();
        Path build = project.getLayout().getBuildDirectory().get().getAsFile().toPath();
        Path root = project.getProjectDir().toPath();
        if (path.startsWith(build)) {
            return "build:" + build.relativize(path).toString().replace(File.separatorChar, '/');
        }
        if (path.startsWith(root)) {
            return "project:" + root.relativize(path).toString().replace(File.separatorChar, '/');
        }
        return "outside:" + role + directory.getName();
    }

    /** The jars of the project itself, without its compiled Grails views. */
    public Map<File, List<File>> jars() {
        return jars(project.getTasks()::findByName, false);
    }

    /**
     * The jar of a source set with the directories of that source set that the graph knows. A directory that a
     * build script adds to the output of the source set is not among them, so what the jar has from there counts
     * as content of the jar.
     *
     * @param jarTasks  name of a jar task to the task, or to {@code null}
     * @param withViews whether the jar of the main classes can have the compiled Grails views
     */
    public Map<File, List<File>> jars(Function<String, Task> jarTasks, boolean withViews) {
        Map<File, List<File>> result = new HashMap<>();
        for (SourceSet sourceSet : mainSourceSets()) {
            if (jarTasks.apply(sourceSet.getJarTaskName()) instanceof AbstractArchiveTask jar) {
                List<File> builtFrom = new ArrayList<>(sourceSet.getOutput().getClassesDirs().getFiles());
                if (sourceSet.getOutput().getResourcesDir() != null) {
                    builtFrom.add(sourceSet.getOutput().getResourcesDir());
                }
                if (withViews && sourceSet.getName().equals(SourceSet.MAIN_SOURCE_SET_NAME)) {
                    builtFrom.addAll(project.files(viewClassesDirs()).getFiles());
                }
                result.put(jar.getArchiveFile().get().getAsFile(), builtFrom);
            }
        }
        return result;
    }

    public static Iterable<SourceSet> sourceSets(Project project) {
        SourceSetContainer sourceSets = project.getExtensions().findByType(SourceSetContainer.class);
        return sourceSets == null ? List.of() : sourceSets;
    }

    /** Without the resource directories. */
    public static Set<File> sourceDirs(List<SourceSet> sourceSets) {
        Set<File> result = new TreeSet<>();
        for (SourceSet sourceSet : sourceSets) {
            result.addAll(sourceSet.getAllSource().getSrcDirs());
            if (sourceSet.getExtensions().findByName("kotlin") instanceof SourceDirectorySet kotlin) {
                result.addAll(kotlin.getSrcDirs());
            }
            result.removeAll(sourceSet.getResources().getSrcDirs());
        }
        return result;
    }

    private static Set<File> resourceDirs(List<SourceSet> sourceSets) {
        Set<File> result = new TreeSet<>();
        for (SourceSet sourceSet : sourceSets) {
            result.addAll(sourceSet.getResources().getSrcDirs());
        }
        return result;
    }

    // By name: the plugin must work without the Grails plugins on its class path.
    private static boolean isGrailsViewCompiler(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().startsWith(GRAILS_VIEW_PACKAGE)) {
                return true;
            }
        }
        return false;
    }
}
