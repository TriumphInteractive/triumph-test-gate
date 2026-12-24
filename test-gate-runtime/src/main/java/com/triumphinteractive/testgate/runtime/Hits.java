package com.triumphinteractive.testgate.runtime;

/** Entered methods by id. A separate object, so that the garbage collector can tell when no thread writes to it any more. */
final class Hits {

    final boolean[] entered;

    Hits(int capacity) {
        entered = new boolean[capacity];
    }
}
