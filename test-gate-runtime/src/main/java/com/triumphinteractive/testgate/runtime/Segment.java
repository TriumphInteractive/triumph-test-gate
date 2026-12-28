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
    /** Classes of which a test compiled another version in this time. */
    final Set<String> versions = new TreeSet<>();
    /** The segment that has the hits of this one, after they became one. */
    Segment joined;

    /** The array of the segment while it pauses, and whether the store lists the segment. Guarded by {@link HitStore}. */
    Hits paused;
    boolean listed;

    /** Test classes that get the hits. */
    final Set<String> tests = new TreeSet<>();
    /** The hits also belong to the boot set. */
    boolean boot;
    /** What did that, for the note at the end of the recording, or null while they do not. */
    String cause;
    /** Containers that have not outlived a test class yet. If one of them does, the hits also belong to the boot set. */
    final Set<String> fresh = new HashSet<>();
    /** A callback ran. The hits also belong to the boot set if a test class of the segment uses something that is kept. */
    boolean callbacks;
    /** Test classes that opened a callback window which outlived them into this segment. */
    final Set<String> callbackOpeners = new TreeSet<>();
    /** An object that nothing sees end kept something. If the segment has hits, its test classes use what is kept. */
    boolean usedIfEntered;
    /** What makes the recording uncertain if the hits belong to the boot set. */
    final Set<String> doubts = new TreeSet<>();
    /** No test class was running. */
    boolean gap;
    /** A gap that no test class precedes. */
    boolean first;
    /** The test class that ended a gap. */
    String next;
}
