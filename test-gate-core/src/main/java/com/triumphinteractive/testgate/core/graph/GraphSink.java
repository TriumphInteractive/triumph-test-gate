package com.triumphinteractive.testgate.core.graph;

/** Receives the output of a {@link GraphContributor}. */
public interface GraphSink {

    /** Adds the edge "{@code source} depends on {@code target}". */
    void edge(String source, String target, String kind);

    /** Declares that the graph models this file. Files that nothing declares escalate to a full run. */
    void file(String repoRelativePath);

    /**
     * Declares that this file could not be analyzed: any change to it escalates to a full run. It may also depend on
     * anything, so what depends on it is affected by every change.
     */
    void unanalyzable(String repoRelativePath, String reason);

    /**
     * Declares that something unknown may use this file: any change to it escalates to a full run. Everything that the
     * file itself depends on has an edge, so a change elsewhere affects it only through those.
     */
    void unknownUsers(String repoRelativePath, String reason);
}
