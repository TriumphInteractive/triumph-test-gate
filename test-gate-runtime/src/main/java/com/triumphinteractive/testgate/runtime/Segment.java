package com.triumphinteractive.testgate.runtime;

import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * A stretch of time with one attribution. The attribution is guarded by {@link RecorderState}, the hits by
 * {@link HitStore}.
 */
final class Segment {

    final BitSet entered = new BitSet();
    /** The segment that has the hits of this one, after they became one. */
    Segment joined;

    /** Test classes that get the hits. */
    final Set<String> tests = new TreeSet<>();
    /** The hits also belong to the boot set. */
    boolean boot;
    /** Containers that have not outlived a test class yet. If one of them does, the hits also belong to the boot set. */
    final Set<String> fresh = new HashSet<>();
    /** No test class was running. */
    boolean gap;
    /** A gap that no test class precedes. */
    boolean first;
    /** The test class that ended a gap. */
    String next;
}
