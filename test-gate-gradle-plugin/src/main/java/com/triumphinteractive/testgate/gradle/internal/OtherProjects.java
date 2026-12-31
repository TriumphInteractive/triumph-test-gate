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
    private final ArrayList<Output> checked;

    /** What a disabled task left, or what a loose compiler makes. A second writer can replace a file, not a tree. */
    public record Output(String task, String path, boolean disabled, Set<String> ends, Set<String> afterWriter) {
        private boolean used(Map<String, TaskInputs.Reads> seen) {
            boolean replaced = !afterWriter.isEmpty() && Files.isRegularFile(Path.of(path), LinkOption.NOFOLLOW_LINKS);
            return path.equals(CurrentBuild.UNKNOWN) || seen.entrySet().stream().anyMatch(entry ->
                    !entry.getKey().equals(task) && !ends.contains(entry.getKey())
                            && !(replaced && afterWriter.contains(entry.getKey()))
                            && entry.getValue().directories().contains(path));
        }
    }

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
        this(unknown, Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), List.of(), List.of());
    }

    /**
     * @param sources     source directories of the covered projects, each with the path of its project
     * @param notFollowed covered projects whose code can change more than classes, each with the reason
     * @param unrelated   source directories that no task before the tests belongs to, each with the path of its project
     * @param built       what this build makes, each with the path of its project
     * @param code        those of them that have the classes of a covered project
     * @param checked     outputs that matter only if a task reads them
     */
    public OtherProjects(Map<String, String> sources, Map<String, String> notFollowed, Map<String, String> unrelated,
            Map<String, String> built, Collection<String> code, Collection<Reader> readers, Collection<Output> checked) {
        this(null, sources, notFollowed, unrelated, built, code, readers, checked);
    }

    private OtherProjects(String unknown, Map<String, String> sources, Map<String, String> notFollowed,
            Map<String, String> unrelated, Map<String, String> built, Collection<String> code,
            Collection<Reader> readers, Collection<Output> checked) {
        this.unknown = unknown;
        this.sources = new TreeMap<>(sources);
        this.notFollowed = new TreeMap<>(notFollowed);
        this.unrelated = new TreeMap<>(unrelated);
        this.built = new TreeMap<>(built);
        this.code = new TreeSet<>(code);
        this.readers = new ArrayList<>(readers);
        this.checked = new ArrayList<>(checked);
    }

    /** @param seen what the tasks read, by their paths. One that is not there may read everything */
    public Answer ask(Map<String, TaskInputs.Reads> seen) {
        SortedMap<String, String> notes = new TreeMap<>(notFollowed);
        Set<String> unrelatedDirs = new TreeSet<>(unrelated.keySet());
        Map<String, Boolean> used = new TreeMap<>();
        for (Output output : checked) {
            if (!output.disabled()) {
                used.merge(output.task(), output.used(seen), Boolean::logicalOr);
            } else if (output.used(seen) && (output.path().equals(CurrentBuild.UNKNOWN)
                    || Files.exists(Path.of(output.path()), LinkOption.NOFOLLOW_LINKS))) {
                unrelatedDirs.clear();
                noteAll(notes, output.task() + " is switched off, and a task reads what it left");
            }
        }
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
            boolean compiler = reader.compiler() || Boolean.FALSE.equals(used.get(reader.path()));
            reads.directories().stream().filter(sources::containsKey).filter(directory -> !compiler
                    || !sources.get(directory).equals(reader.project())).forEach(directory -> notes.putIfAbsent(
                            sources.get(directory), reader.path() + " reads its sources"));
            if (reads.undeclaredProcessor()) {
                noteAll(notes, "an annotation processor path has a file that this build makes, and does not declare "
                        + "the task that does, or cannot be read");
            }
            if (compiler) {
                continue;
            }
            // Whatever it makes says nothing about the code in it. Nobody knows whose code that is and who finds it.
            for (String directory : reads.directories()) {
                String owner = built.get(directory);
                boolean own = reader.project().equals(owner);
                if (sources.containsValue(owner)
                        && (own ? reader.ownUser() && code.contains(directory) : reader.user())) {
                    noteAll(notes, reader.path() + " reads what " + owner + " builds");
                }
                if (!own && reader.user()) {
                    unrelatedDirs.removeIf(path -> unrelated.get(path).equals(owner));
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
