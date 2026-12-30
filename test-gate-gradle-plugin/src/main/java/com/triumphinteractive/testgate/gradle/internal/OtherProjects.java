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
 * What the plan knows about the other projects of the build: which files the tasks before the tests read decides
 * whether an edit there can be followed or left out. The rules are in docs/CONTRACTS.md, section 14.
 */
public final class OtherProjects {

    // Plain collections: the configuration cache stores this object with the plan.
    private final TreeMap<String, String> notCovered;
    private final TreeMap<String, String> sources;
    private final TreeMap<String, String> notFollowed;
    private final ArrayList<String> unrelated;
    private final FileCollection compilers;
    private final TreeMap<String, FileCollection> readers;
    private final FileCollection processorPaths;
    private final HashSet<String> declaredProcessors;
    private final ArrayList<String> built;

    /**
     * @param notes           why every change in a project runs all tests
     * @param notFollowedDirs source directories in which every change does
     * @param unrelatedDirs   source directories that no test has to do with
     */
    public record Answer(SortedMap<String, String> notes, Set<String> notFollowedDirs, Set<String> unrelatedDirs) {
    }

    /** Nothing is known, so there is nothing to follow and nothing to leave out. */
    public OtherProjects(Map<String, String> notCovered) {
        this(notCovered, Map.of(), Map.of(), Set.of(), null, Map.of(), null, Set.of(), Set.of());
    }

    /**
     * @param notCovered         projects that the engine does not know, each with the reason
     * @param sources            source directories of the covered projects, each with the path of its project
     * @param notFollowed        covered projects whose code can change more than classes, each with the reason
     * @param unrelated          source directories that no task before the tests belongs to
     * @param compilers          inputs of the compilers before the tests
     * @param readers            test tasks and other tasks before the tests, each with its inputs
     * @param processorPaths     annotation processor paths of these compilers
     * @param declaredProcessors files on them that a declared dependency builds
     * @param built              build directories of all projects, and outputs of tasks
     */
    public OtherProjects(Map<String, String> notCovered, Map<String, String> sources, Map<String, String> notFollowed,
            Collection<String> unrelated, FileCollection compilers, Map<String, FileCollection> readers,
            FileCollection processorPaths, Collection<String> declaredProcessors, Collection<String> built) {
        this.notCovered = new TreeMap<>(notCovered);
        this.sources = new TreeMap<>(sources);
        this.notFollowed = new TreeMap<>(notFollowed);
        this.unrelated = new ArrayList<>(unrelated);
        this.compilers = compilers;
        this.readers = new TreeMap<>(readers);
        this.processorPaths = processorPaths;
        this.declaredProcessors = new HashSet<>(declaredProcessors);
        this.built = new ArrayList<>(built);
    }

    /** Looks at the inputs now. Ask when the tasks that build something for the tests have run. */
    public Answer ask() {
        SortedMap<String, String> notes = new TreeMap<>(notFollowed);
        Set<String> unrelatedDirs = new TreeSet<>(unrelated);
        // The compiler of a project reads its sources, and what that changes is in its classes.
        unrelatedDirs.removeAll(ReadDirectories.among(unrelatedDirs, compilers));
        readers.forEach((task, inputs) -> {
            unrelatedDirs.removeAll(ReadDirectories.among(unrelatedDirs, inputs));
            ReadDirectories.among(sources.keySet(), inputs).forEach(
                    directory -> notes.putIfAbsent(sources.get(directory), task + " reads its sources"));
        });
        if (!sources.isEmpty() && !ReadDirectories.among(built, this::undeclaredProcessors).isEmpty()) {
            sources.values().forEach(project -> notes.putIfAbsent(project, "an annotation processor path has a file "
                    + "that this build makes, and does not declare the task that does, or cannot be read"));
        }
        Set<String> notFollowedDirs = new TreeSet<>(sources.keySet());
        notFollowedDirs.removeIf(directory -> !notes.containsKey(sources.get(directory)));
        notCovered.forEach(notes::putIfAbsent);
        return new Answer(notes, notFollowedDirs, unrelatedDirs);
    }

    private Iterator<File> undeclaredProcessors() {
        List<File> result = new ArrayList<>(processorPaths.getFiles());
        result.removeIf(file -> declaredProcessors.contains(file.getAbsolutePath()));
        return result.iterator();
    }
}
