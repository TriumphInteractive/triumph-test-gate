package com.triumphinteractive.testgate.gradle.internal;

import java.util.Collection;
import java.util.HashSet;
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
    private final TreeMap<String, String> writers;
    private final TreeMap<String, String> built;
    private final String own;
    private final TaskInputs ownInputs;
    private final TreeSet<String> elsewhere;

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
        this(unknown, Map.of(), Map.of(), Set.of(), Map.of(), Map.of(), null, Map.of());
    }

    /**
     * @param sources     source directories of the covered projects, each with the path of its project
     * @param notFollowed covered projects whose code can change more than classes, each with the reason
     * @param unrelated   source directories that no task before the tests belongs to
     * @param writers     tasks that can write classes or resources, each with the path of its project
     * @param built       what this build makes, each with the path of its project
     * @param own         path of the project of the plan
     * @param inputs      path of a project to the inputs of its tasks. The plan only looks at its own ones
     */
    public OtherProjects(Map<String, String> sources, Map<String, String> notFollowed, Collection<String> unrelated,
            Map<String, String> writers, Map<String, String> built, String own, Map<String, TaskInputs> inputs) {
        this(null, sources, notFollowed, unrelated, writers, built, own, inputs);
    }

    private OtherProjects(String unknown, Map<String, String> sources, Map<String, String> notFollowed,
            Collection<String> unrelated, Map<String, String> writers, Map<String, String> built, String own,
            Map<String, TaskInputs> inputs) {
        this.unknown = unknown;
        this.sources = new TreeMap<>(sources);
        this.notFollowed = new TreeMap<>(notFollowed);
        this.unrelated = new TreeSet<>(unrelated);
        this.writers = new TreeMap<>(writers);
        this.built = new TreeMap<>(built);
        this.own = own;
        this.ownInputs = own == null ? null : inputs.get(own);
        this.elsewhere = new TreeSet<>(inputs.keySet());
        if (own != null) {
            elsewhere.remove(own);
        }
    }

    /**
     * Looks at the inputs of the own project now. Ask when the tasks that build something for the tests have run.
     *
     * @param observed what the tasks that did run have told
     * @param seen     what the tasks of the other projects read, by the path of the project
     */
    public Answer ask(Map<String, TaskInputs.Reads> observed, Map<String, TaskInputs.Seen> seen) {
        SortedMap<String, String> notes = new TreeMap<>(notFollowed);
        Set<String> unrelatedDirs = new TreeSet<>(unrelated);
        SortedMap<String, TaskInputs.Seen> all = new TreeMap<>();
        if (ownInputs != null) {
            all.put(own, ownInputs.look(observed));
        }
        for (String project : elsewhere) {
            if (seen.containsKey(project)) {
                all.put(project, seen.get(project));
            } else {
                unrelatedDirs.clear();
                noteAll(notes, "the task that looks at what the tasks of " + project + " read did not run");
            }
        }
        SortedMap<String, Set<String>> read = new TreeMap<>();
        SortedMap<String, Set<String>> used = new TreeMap<>();
        Set<String> unknownTasks = new HashSet<>();
        all.values().forEach(inputs -> {
            // The compiler of a project reads its sources, and what that changes is in its classes.
            unrelatedDirs.removeAll(inputs.compiled());
            read.putAll(inputs.read());
            used.putAll(inputs.used());
            unknownTasks.addAll(inputs.unknown());
        });
        read.forEach((task, directories) -> {
            unrelatedDirs.removeAll(directories);
            directories.stream().filter(sources::containsKey).forEach(
                    directory -> notes.putIfAbsent(sources.get(directory), task + (unknownTasks.contains(task)
                            ? " can run after testGatePlan, and only it knows whether it reads its sources"
                            : " reads its sources")));
        });
        if (all.values().stream().anyMatch(TaskInputs.Seen::undeclaredProcessor)) {
            noteAll(notes, "an annotation processor path has a file that this build makes, and does not declare the "
                    + "task that does, or cannot be read");
        }
        // A declared use has a note already. Of any other one it is not known whose code the file has.
        used.forEach((task, directories) -> {
            Set<String> owners = new HashSet<>(sources.values());
            owners.remove(writers.get(task));
            owners.removeAll(notFollowed.keySet());
            if (directories.stream().map(built::get).anyMatch(owners::contains)) {
                noteAll(notes, task + " reads what another project builds, does not declare the task that does, and "
                        + "writes classes or resources");
            }
        });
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
