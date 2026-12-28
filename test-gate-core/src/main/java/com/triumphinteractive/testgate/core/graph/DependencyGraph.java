package com.triumphinteractive.testgate.core.graph;

import java.util.Collections;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Static graph of one commit.
 *
 * @param commitSha         commit that the classes were compiled from, or {@code null} for a dirty working tree
 * @param sourcesDigest     {@link SourcesDigest} of the sources that the classes were compiled from
 * @param classes           by internal name
 * @param tests             test task path to the fully qualified names of its top-level test classes
 * @param undecidedTests    those {@code tests} that may contain no test: only a run can tell
 * @param declaredFiles     repository-relative paths that contributors model
 * @param unanalyzableFiles repository-relative paths that could not be analyzed, with the reason
 * @param unknownUsers      repository-relative paths whose dependencies are known, but not everything that uses them,
 *                          with the reason
 * @param calledNames       names of methods that Groovy code of the project calls on an object of unknown type. Such a
 *                          call can get to any method with this name, also to a private one of another class.
 *                          With the source type and a {@code #} before the name, if a closure of that type calls a
 *                          method that the type has, but its delegate may have too
 */
public record DependencyGraph(
        String commitSha,
        String sourcesDigest,
        SortedMap<String, ClassInfo> classes,
        SortedSet<Edge> edges,
        SortedMap<String, SortedSet<String>> tests,
        SortedSet<String> undecidedTests,
        SortedSet<String> declaredFiles,
        SortedMap<String, String> unanalyzableFiles,
        SortedMap<String, String> unknownUsers,
        SortedSet<String> calledNames) {

    public static final int SCHEMA_VERSION = 5;

    /** A previously recorded test moved out of this task if discovery still finds it, but only elsewhere. */
    public boolean movedFrom(String task, String test) {
        return !tests.getOrDefault(task, Collections.emptySortedSet()).contains(test)
                && tests.values().stream().anyMatch(names -> names.contains(test));
    }

    /** Whether something outside of the source of the type may call a method of the type by its name alone. */
    public boolean isCalledByName(String type, String method) {
        return DynamicCalls.isCalled(calledNames, type, method);
    }

    /** A graph without undecided tests, contributor files, and names of calls. */
    public DependencyGraph(
            String commitSha,
            String sourcesDigest,
            SortedMap<String, ClassInfo> classes,
            SortedSet<Edge> edges,
            SortedMap<String, SortedSet<String>> tests) {
        this(commitSha, sourcesDigest, classes, edges, tests, Collections.emptySortedSet(), Collections.emptySortedSet(),
                Collections.emptySortedMap(), Collections.emptySortedMap(), Collections.emptySortedSet());
    }

    /** The same graph with another digest for its sources. */
    public DependencyGraph withSourcesDigest(String digest) {
        return new DependencyGraph(commitSha, digest, classes, edges, tests, undecidedTests, declaredFiles,
                unanalyzableFiles, unknownUsers, calledNames);
    }
}
