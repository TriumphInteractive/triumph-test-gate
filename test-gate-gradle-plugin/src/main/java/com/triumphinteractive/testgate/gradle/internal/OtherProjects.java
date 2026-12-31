package com.triumphinteractive.testgate.gradle.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What the plan knows about the other projects of the build: which files the tasks before the tests read decides
 * whether an edit there can be followed or left out. The rules are in docs/CONTRACTS.md, section 14.
 */
public final class OtherProjects {

    // Plain collections: the configuration cache stores this object with the plan.
    private final String unknown;
    private final TreeMap<String, String> sources;
    private final TreeMap<String, String> notFollowed;
    private final TreeSet<String> unrelated;
    private final TreeMap<String, String> built;
    private final ArrayList<Reader> readers;

    /**
     * A task that can run before a test.
     *
     * @param path     path of the task
     * @param project  path of its project
     * @param compiler whether it compiles
     * @param maker    whether classes or resources are made with what it writes
     * @param disabled whether it is switched off, so that it reads nothing unless it says so
     */
    public record Reader(String path, String project, boolean compiler, boolean maker, boolean disabled) {
    }

    /**
     * @param notes           why every change in a project runs all tests
     * @param sourceDirs      source directories of the covered projects
     * @param notFollowedDirs those of them in which every change does
     * @param unrelatedDirs   source directories that no test has to do with
     */
    public record Answer(SortedMap<String, String> notes, Set<String> sourceDirs, Set<String> notFollowedDirs,
            Set<String> unrelatedDirs) {
    }

    /**
     * Nothing is known, so there is nothing to follow and nothing to leave out.
     *
     * @param unknown the reason, or {@code null} if nobody has to read it
     */
    public OtherProjects(String unknown) {
        this(unknown, Map.of(), Map.of(), Set.of(), Map.of(), List.of());
    }

    /**
     * @param sources     source directories of the covered projects, each with the path of its project
     * @param notFollowed covered projects whose code can change more than classes, each with the reason
     * @param unrelated   source directories that no task before the tests belongs to
     * @param built       what this build makes, each with the path of its project
     */
    public OtherProjects(Map<String, String> sources, Map<String, String> notFollowed, Collection<String> unrelated,
            Map<String, String> built, Collection<Reader> readers) {
        this(null, sources, notFollowed, unrelated, built, readers);
    }

    private OtherProjects(String unknown, Map<String, String> sources, Map<String, String> notFollowed,
            Collection<String> unrelated, Map<String, String> built, Collection<Reader> readers) {
        this.unknown = unknown;
        this.sources = new TreeMap<>(sources);
        this.notFollowed = new TreeMap<>(notFollowed);
        this.unrelated = new TreeSet<>(unrelated);
        this.built = new TreeMap<>(built);
        this.readers = new ArrayList<>(readers);
    }

    /** @param seen what the tasks read, by their paths. One that is not there may read everything */
    public Answer ask(Map<String, TaskInputs.Reads> seen) {
        SortedMap<String, String> notes = new TreeMap<>(notFollowed);
        Set<String> unrelatedDirs = new TreeSet<>(unrelated);
        for (Reader reader : readers) {
            TaskInputs.Reads reads = seen.get(reader.path());
            if (reads == null) {
                if (!reader.disabled()) {
                    unrelatedDirs.clear();
                    noteAll(notes, "it is not known what " + reader.path() + " reads, because a condition skipped it or "
                            + "it can run after testGatePlan");
                }
                continue;
            }
            unrelatedDirs.removeAll(reads.directories());
            // The compiler of a project reads its sources, and what that changes is in its classes.
            if (!reader.compiler()) {
                reads.directories().stream().filter(sources::containsKey).forEach(directory -> notes.putIfAbsent(
                        sources.get(directory), reader.path() + " reads its sources"));
            }
            if (reads.undeclaredProcessor()) {
                noteAll(notes, "an annotation processor path has a file that this build makes, and does not declare "
                        + "the task that does, or cannot be read");
            }
            // A declared use has a note already. Of any other one it is not known whose code the file has.
            Set<String> owners = new HashSet<>(sources.values());
            owners.remove(reader.project());
            owners.removeAll(notFollowed.keySet());
            if (reader.maker() && reads.directories().stream().map(built::get).anyMatch(owners::contains)) {
                noteAll(notes, reader.path() + " reads what another project builds and does not declare the task that "
                        + "does, and classes or resources are made with it");
            }
        }
        Set<String> notFollowedDirs = new TreeSet<>(sources.keySet());
        notFollowedDirs.removeIf(directory -> !notes.containsKey(sources.get(directory)));
        if (unknown != null) {
            notes.put("other projects", unknown);
        }
        return new Answer(notes, new TreeSet<>(sources.keySet()), notFollowedDirs, unrelatedDirs);
    }

    private void noteAll(Map<String, String> notes, String reason) {
        sources.values().forEach(project -> notes.putIfAbsent(project, reason));
    }
}
