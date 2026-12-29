package com.triumphinteractive.testgate.runtime;

/** Entered methods by id. A separate object, so that the garbage collector can tell when no thread writes to it any more. */
final class Hits {

    final boolean[] entered;
    /**
     * Where the hits of threads belong that have nothing to do with the open windows, or null. The two fields are set
     * before the object is published again; a thread that still has it from the last time may see either value, and both
     * were right at some moment since it read the object.
     */
    Hits aside;
    OpenWindows windows;

    Hits(int capacity) {
        entered = new boolean[capacity];
    }
}
