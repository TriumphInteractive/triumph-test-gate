package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.nio.file.Path;
import java.util.SortedMap;

/** Read-only view of the project for a {@link GraphContributor}. */
public interface GraphContext {

    ProjectLayout layout();

    /** All scanned project classes, by internal name. */
    SortedMap<String, ClassInfo> classes();

    /** Bytes of a class from {@link #classes()}. */
    byte[] classBytes(String internalName);

    /** Repository-relative path with forward slashes. */
    String relativize(Path file);
}
