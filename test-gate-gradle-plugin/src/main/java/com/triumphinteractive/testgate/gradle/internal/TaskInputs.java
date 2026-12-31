package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.gradle.api.file.FileCollection;

/**
 * The inputs of the tasks of one project that can run before a test. Only a task of that project may look at them, or
 * store them in the configuration cache: finding a file can resolve a configuration, and that needs the lock of the
 * project in a parallel build.
 */
public final class TaskInputs {

    // Plain collections: the configuration cache stores this object with its task.
    private final TreeSet<String> sources;
    private final TreeSet<String> built;
    private final FileCollection compilers;
    private final TreeMap<String, FileCollection> readers;
    private final TreeSet<String> writers;
    private final FileCollection processorPaths;
    private final HashSet<String> declaredProcessors;

    /**
     * What the inputs are in. A task whose inputs cannot be read counts as a reader of every directory.
     *
     * @param compiled            source directories that a compiler reads
     * @param read                other task to the source directories that it reads
     * @param used                task that can write classes or resources to the built directories that it reads
     * @param undeclaredProcessor whether an annotation processor path has a file of this build that no declared
     *                            dependency builds
     */
    public record Seen(Set<String> compiled, SortedMap<String, Set<String>> read, SortedMap<String, Set<String>> used,
            boolean undeclaredProcessor) {
    }

    /**
     * @param sources            the source directories that matter
     * @param built              what this build makes: build directories and outputs of tasks
     * @param compilers          inputs of the compilers
     * @param readers            the other tasks, each with its inputs
     * @param writers            those of them that can write classes or resources
     * @param processorPaths     annotation processor paths of the compilers
     * @param declaredProcessors files on them that a declared dependency builds
     */
    public TaskInputs(Collection<String> sources, Collection<String> built, FileCollection compilers,
            Map<String, FileCollection> readers, Collection<String> writers, FileCollection processorPaths,
            Collection<String> declaredProcessors) {
        this.sources = new TreeSet<>(sources);
        this.built = new TreeSet<>(built);
        this.compilers = compilers;
        this.readers = new TreeMap<>(readers);
        this.writers = new TreeSet<>(writers);
        this.processorPaths = processorPaths;
        this.declaredProcessors = new HashSet<>(declaredProcessors);
    }

    /** Looks at the inputs now. Ask when the tasks that build something for the tests have run. */
    public Seen look() {
        SortedMap<String, Set<String>> read = new TreeMap<>();
        readers.forEach((task, inputs) -> read.put(task, ReadDirectories.among(sources, inputs)));
        SortedMap<String, Set<String>> used = new TreeMap<>();
        writers.forEach(task -> used.put(task, ReadDirectories.among(built, readers.get(task))));
        return new Seen(ReadDirectories.among(sources, compilers), read, used,
                !ReadDirectories.among(built, this::undeclaredProcessors).isEmpty());
    }

    private Iterator<File> undeclaredProcessors() {
        List<File> result = new ArrayList<>(processorPaths.getFiles());
        result.removeIf(file -> declaredProcessors.contains(file.getAbsolutePath()));
        return result.iterator();
    }
}
