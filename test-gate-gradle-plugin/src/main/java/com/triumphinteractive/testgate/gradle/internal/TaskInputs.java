package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.compile.CompileOptions;
import org.gradle.api.tasks.compile.GroovyCompile;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * What the tasks of one project read that can run before a test.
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
    private final TreeSet<String> tasks = new TreeSet<>();
    private final TreeSet<String> compilers = new TreeSet<>();
    private final TreeSet<String> writers = new TreeSet<>();
    private final TreeSet<String> earlier = new TreeSet<>();
    private final TreeMap<String, FileCollection> kept = new TreeMap<>();
    private final TreeMap<String, FileCollection> keptProcessors = new TreeMap<>();

    /** What a task is to the tests. */
    public enum Kind {
        COMPILER, OTHER,
        /** Can write classes or resources. */
        WRITER
    }

    /**
     * What the inputs of one task are in.
     *
     * @param directories         source directories, and for a writer also what the build makes
     * @param undeclaredProcessor whether its annotation processor path has a file of this build that no declared
     *                            dependency builds
     */
    public record Reads(Set<String> directories, boolean undeclaredProcessor) {
    }

    /**
     * What the inputs of the tasks of a project are in.
     *
     * @param compiled            source directories that a compiler reads
     * @param read                other task to the source directories that it reads
     * @param used                writer to the built directories that it reads
     * @param unknown             those of these tasks that count as readers of everything
     * @param undeclaredProcessor as in {@link Reads}, for one of the tasks
     */
    public record Seen(Set<String> compiled, SortedMap<String, Set<String>> read, SortedMap<String, Set<String>> used,
            Set<String> unknown, boolean undeclaredProcessor) {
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

    /** The plan waits for this task. If a condition skips it, it reads nothing. */
    public void observe(Task task, Kind kind, boolean processors, Provider<CurrentBuild> build) {
        add(task, kind);
        earlier.add(task.getPath());
        task.usesService(build);
        task.onlyIf("the test gate looks at the inputs of this task",
                new Observer(new TreeSet<>(directories(task.getPath())), processors ? new TreeSet<>(built) : null,
                        declaredProcessors, build));
    }

    /** This task can run after the plan. */
    public void keep(Task task, Kind kind, boolean processors) {
        add(task, kind);
        kept.put(task.getPath(), task.getInputs().getFiles());
        if (processors) {
            keptProcessors.put(task.getPath(), processorPath(task));
        }
    }

    /** Nobody can tell what this task reads. */
    public void add(Task task, Kind kind) {
        tasks.add(task.getPath());
        if (kind == Kind.COMPILER) {
            compilers.add(task.getPath());
        } else if (kind == Kind.WRITER) {
            writers.add(task.getPath());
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
            build.get().read(task.getPath(), new Reads(
                    ReadDirectories.among(directories, task.getInputs().getFiles()),
                    built != null && isUndeclared(built, processorPath(task), declaredProcessors)));
            return true;
        }
    }

    private Set<String> directories(String task) {
        Set<String> result = new TreeSet<>(sources);
        if (writers.contains(task)) {
            result.addAll(built);
        }
        return result;
    }

    /**
     * Ask when the tasks that build something for the tests have run.
     *
     * @param observed what the tasks that did run have told
     */
    public Seen look(Map<String, Reads> observed) {
        Set<String> compiled = new TreeSet<>();
        SortedMap<String, Set<String>> read = new TreeMap<>();
        SortedMap<String, Set<String>> used = new TreeMap<>();
        boolean undeclaredProcessor = false;
        for (String task : tasks) {
            Reads reads = observed.containsKey(task) ? observed.get(task) : look(task);
            undeclaredProcessor |= reads.undeclaredProcessor();
            Set<String> readSources = new TreeSet<>(reads.directories());
            readSources.retainAll(sources);
            if (compilers.contains(task)) {
                compiled.addAll(readSources);
            } else {
                read.put(task, readSources);
            }
            if (writers.contains(task)) {
                Set<String> readBuilt = new TreeSet<>(reads.directories());
                readBuilt.retainAll(built);
                used.put(task, readBuilt);
            }
        }
        Set<String> unknown = new TreeSet<>(tasks);
        unknown.removeAll(observed.keySet());
        unknown.removeAll(earlier);
        unknown.removeAll(kept.keySet());
        return new Seen(compiled, read, used, unknown, undeclaredProcessor);
    }

    private Reads look(String task) {
        if (earlier.contains(task)) {
            return new Reads(Set.of(), false);
        }
        Set<String> directories = directories(task);
        return new Reads(kept.containsKey(task) ? ReadDirectories.among(directories, kept.get(task)) : directories,
                keptProcessors.containsKey(task)
                        && isUndeclared(built, keptProcessors.get(task), declaredProcessors));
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
