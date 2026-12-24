package com.triumphinteractive.testgate.core.graph;

import java.io.IOException;

/** Adds framework edges to the static graph. Found with {@link java.util.ServiceLoader}. */
public interface GraphContributor {

    /** Adapter that owns this contributor. It runs only if the request enables that adapter. */
    String adapter();

    /**
     * An exception fails graph creation, which fails the gate closed. Contributors must not swallow a file that they
     * cannot parse: they call {@link GraphSink#unanalyzable} instead.
     */
    void contribute(GraphContext context, GraphSink sink) throws IOException;
}
