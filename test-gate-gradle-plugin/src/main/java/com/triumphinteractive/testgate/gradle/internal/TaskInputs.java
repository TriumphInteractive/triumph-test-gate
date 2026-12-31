package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.compile.AbstractCompile;
import org.gradle.api.tasks.compile.CompileOptions;
import org.gradle.api.tasks.compile.GroovyCompile;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Finds out what the tasks of one project read, and tells it to {@link CurrentBuild}.
 *
 * <p>A task that runs before the plan tells that itself. The inputs of the others are kept for the plan, if they can
 * be: the configuration cache does not store an input that refers to its own task with another task. Only a task of the
 * same project may keep them. To find a file can resolve a configuration, and in a parallel build that needs the lock
 * of the project.
 */
public final class TaskInputs {

    // Plain collections: the configuration cache stores this object with its task.
    private final TreeSet<String> sources;
    private final TreeSet<String> built;
    private final HashSet<String> declaredProcessors;
    private final TreeMap<String, FileCollection> kept = new TreeMap<>();
    private final TreeMap<String, FileCollection> keptProcessors = new TreeMap<>();
    private final HashSet<String> keptMakers = new HashSet<>();

    /**
     * What the inputs of a task are in.
     *
     * @param directories         source directories, and for a maker also what the build makes
     * @param undeclaredProcessor whether its annotation processor path has a file of this build that no declared
     *                            dependency builds
     */
    public record Reads(Set<String> directories, boolean undeclaredProcessor) {
    }

    /**
     * @param sources            the source directories that matter
     * @param built              what this build makes: build directories and outputs of tasks
     * @param declaredProcessors files on annotation processor paths that a declared dependency builds
     */
    public TaskInputs(Collection<String> sources, Collection<String> built, Collection<String> declaredProcessors) {
        this.sources = new TreeSet<>(sources);
        this.built = new TreeSet<>(built);
        this.declaredProcessors = new HashSet<>(declaredProcessors);
    }

    /**
     * For a task that the plan waits for. It says nothing if a condition skips it.
     *
     * @param maker      whether classes or resources are made with what it writes
     * @param processors whether its annotation processors matter
     */
    public void observe(Task task, boolean maker, boolean processors, Provider<CurrentBuild> build) {
        task.usesService(build);
        task.onlyIf("the test gate looks at the inputs of this task", new Observer(directories(maker),
                processors ? new TreeSet<>(built) : null, declaredProcessors, build));
    }

    /** For a task that can run after the plan. The parameters are those of {@link #observe}. */
    public void keep(Task task, boolean maker, boolean processors) {
        kept.put(task.getPath(), task.getInputs().getFiles());
        if (maker) {
            keptMakers.add(task.getPath());
        }
        if (processors) {
            keptProcessors.put(task.getPath(), processorPath(task));
        }
    }

    public static FileCollection processorPath(Task task) {
        CompileOptions options = task instanceof JavaCompile java ? java.getOptions()
                : task instanceof GroovyCompile groovy ? groovy.getOptions() : null;
        return options == null ? null : options.getAnnotationProcessorPath();
    }

    /** No record: the configuration cache of Gradle 9.0 and 9.4 cannot restore one. */
    private static final class Observer implements Spec<Task> {

        private final TreeSet<String> directories;
        private final TreeSet<String> built;
        private final HashSet<String> declaredProcessors;
        private final Provider<CurrentBuild> build;

        /** @param built {@code null} if the annotation processors do not matter */
        Observer(TreeSet<String> directories, TreeSet<String> built, HashSet<String> declaredProcessors,
                Provider<CurrentBuild> build) {
            this.directories = directories;
            this.built = built;
            this.declaredProcessors = declaredProcessors;
            this.build = build;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            // A compiler without sources does not run. That of Groovy may even have no Groovy to look for.
            boolean idle = task instanceof AbstractCompile compiler && compiler.getSource().isEmpty();
            build.get().read(task.getPath(), idle ? new Reads(Set.of(), false) : new Reads(
                    ReadDirectories.among(directories, task.getInputs().getFiles()),
                    built != null && isUndeclared(built, processorPath(task), declaredProcessors)));
            return true;
        }
    }

    private TreeSet<String> directories(boolean maker) {
        TreeSet<String> result = new TreeSet<>(sources);
        if (maker) {
            result.addAll(built);
        }
        return result;
    }

    /** Looks at the inputs that were kept. Ask when the tasks that build something for the tests have run. */
    public void look(CurrentBuild build) {
        kept.forEach((task, files) -> build.read(task, new Reads(
                ReadDirectories.among(directories(keptMakers.contains(task)), files),
                keptProcessors.containsKey(task)
                        && isUndeclared(built, keptProcessors.get(task), declaredProcessors))));
    }

    private static boolean isUndeclared(Set<String> built, FileCollection processors, Set<String> declared) {
        Iterable<File> undeclared = () -> {
            List<File> result = new ArrayList<>(processors.getFiles());
            result.removeIf(file -> declared.contains(file.getAbsolutePath()));
            return result.iterator();
        };
        return !ReadDirectories.among(built, undeclared).isEmpty();
    }
}
