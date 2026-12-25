package com.triumphinteractive.testgate.runtime;

import java.util.BitSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * A stretch of time with one attribution. The attribution is guarded by {@link RecorderState}, the hits by
 * {@link HitStore}.
 */
final class Segment {

    final BitSet entered = new BitSet();

    /** Test classes that get the hits. */
    final Set<String> tests = new TreeSet<>();
    /** The hits also belong to the boot set. */
    boolean boot;
    /** No test class was running. */
    boolean gap;
    /** A gap that no test class precedes. */
    boolean first;
    /** The test class that ended a gap. */
    String next;
}
