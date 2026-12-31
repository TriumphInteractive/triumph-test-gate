package com.triumphinteractive.testgate.gradle.internal;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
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
    private final TreeMap<String, String> unrelated;
    private final TreeMap<String, String> built;
    private final TreeSet<String> code;
    private final ArrayList<Reader> readers;

    /**
     * A task that can run before a test.
     *
     * @param path     path of the task
     * @param project  path of its project
     * @param compiler whether it compiles
     * @param user     whether it matters that it reads what a covered project builds
     * @param ownUser  whether that matters for the classes of its own project too
     * @param disabled {@code null}, or the outputs of a task that is switched off. It reads nothing, unless it says so
     *                 or left something from an earlier build
     */
    public record Reader(String path, String project, boolean compiler, boolean user, boolean ownUser,
            List<String> disabled) {

        /** What cannot be told counts as there, and so does a link that leads nowhere. */
        private boolean leftSomething() {
            return disabled.stream().anyMatch(output -> output.equals(CurrentBuild.UNKNOWN)
                    || Files.exists(Path.of(output), LinkOption.NOFOLLOW_LINKS));
        }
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
        this(unknown, Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), List.of());
    }

    /**
     * @param sources     source directories of the covered projects, each with the path of its project
     * @param notFollowed covered projects whose code can change more than classes, each with the reason
     * @param unrelated   source directories that no task before the tests belongs to, each with the path of its project
     * @param built       what this build makes, each with the path of its project
     * @param code        those of them that have the classes of a covered project
     */
    public OtherProjects(Map<String, String> sources, Map<String, String> notFollowed, Map<String, String> unrelated,
            Map<String, String> built, Collection<String> code, Collection<Reader> readers) {
        this(null, sources, notFollowed, unrelated, built, code, readers);
    }

    private OtherProjects(String unknown, Map<String, String> sources, Map<String, String> notFollowed,
            Map<String, String> unrelated, Map<String, String> built, Collection<String> code,
            Collection<Reader> readers) {
        this.unknown = unknown;
        this.sources = new TreeMap<>(sources);
        this.notFollowed = new TreeMap<>(notFollowed);
        this.unrelated = new TreeMap<>(unrelated);
        this.built = new TreeMap<>(built);
        this.code = new TreeSet<>(code);
        this.readers = new ArrayList<>(readers);
    }

    /** @param seen what the tasks read, by their paths. One that is not there may read everything */
    public Answer ask(Map<String, TaskInputs.Reads> seen) {
        SortedMap<String, String> notes = new TreeMap<>(notFollowed);
        Set<String> unrelatedDirs = new TreeSet<>(unrelated.keySet());
        for (Reader reader : readers) {
            TaskInputs.Reads reads = seen.get(reader.path());
            if (reads == null) {
                if (reader.disabled() == null || reader.leftSomething()) {
                    unrelatedDirs.clear();
                    noteAll(notes, "it is not known what " + reader.path() + " reads, because " + (
                            reader.disabled() == null ? "a condition skipped it or it can run after testGatePlan"
                            : "it is switched off, and what it made in an earlier build is still there"));
                }
                continue;
            }
            unrelatedDirs.removeAll(reads.directories());
            // The compiler of a project reads its sources, and what that changes is in its classes.
            reads.directories().stream().filter(sources::containsKey).filter(directory -> !reader.compiler()
                    || !sources.get(directory).equals(reader.project())).forEach(directory -> notes.putIfAbsent(
                            sources.get(directory), reader.path() + " reads its sources"));
            if (reads.undeclaredProcessor()) {
                noteAll(notes, "an annotation processor path has a file that this build makes, and does not declare "
                        + "the task that does, or cannot be read");
            }
            // Whatever it makes says nothing about the code in it, and nobody knows who finds that and whose code it is.
            for (String directory : reads.directories()) {
                String owner = built.get(directory);
                boolean own = reader.project().equals(owner);
                if (sources.containsValue(owner)
                        && (own ? reader.ownUser() && code.contains(directory) : reader.user())) {
                    noteAll(notes, reader.path() + " reads what " + owner + " builds");
                }
                if (!own && reader.user()) {
                    unrelatedDirs.removeIf(unused -> unrelated.get(unused).equals(owner));
                }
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
