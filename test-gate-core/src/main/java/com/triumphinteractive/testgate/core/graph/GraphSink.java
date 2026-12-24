package com.triumphinteractive.testgate.core.graph;

/** Receives the output of a {@link GraphContributor}. */
public interface GraphSink {

    /** Adds the edge "{@code source} depends on {@code target}". */
    void edge(String source, String target, String kind);

    /** Declares that the graph models this file. Files that nothing declares escalate to a full run. */
    void file(String repoRelativePath);

    /** Declares that this file could not be analyzed: any change to it escalates to a full run. */
    void unanalyzable(String repoRelativePath, String reason);
}
