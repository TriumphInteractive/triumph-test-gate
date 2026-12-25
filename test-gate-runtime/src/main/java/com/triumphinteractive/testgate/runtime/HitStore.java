package com.triumphinteractive.testgate.runtime;

import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Method ids and the hit arrays of all segments.
 *
 * <p>A segment ends or pauses by publishing a new array. Another thread may have read the old one just before and write to it
 * later, so an old array is kept until its {@link Hits} is unreachable: then no thread can write to it.
 *
 * <p>Invariant: every published array has room for every id that was handed out before.
 */
final class HitStore {

    private static final int SPARE = 4096;

    record Method(String className, String signature) {
    }

    private record Retired(boolean[] entered, Segment segment) {
    }

    private final Map<String, String> digests = new TreeMap<>();
    private final Map<Method, Integer> ids = new HashMap<>();
    private final List<Method> methods = new ArrayList<>();
    private final Map<Reference<Hits>, Retired> retired = new HashMap<>();
    private final ReferenceQueue<Hits> unreachable = new ReferenceQueue<>();
    private Segment segment = new Segment();

    HitStore() {
        MethodEntry.current = new Hits(SPARE);
    }

    /**
     * Hands out the ids of a class; a class that is known keeps its ids.
     *
     * @return the ids by name and descriptor
     * @throws IllegalStateException if the class is known with another digest and {@code mayChange} is false
     */
    synchronized Map<String, Integer> register(String className, String digest, Collection<String> signatures,
            boolean mayChange) {
        String known = digests.putIfAbsent(className, digest);
        if (known != null && !known.equals(digest) && !mayChange) {
            throw new IllegalStateException("loaded with two different contents");
        }
        Map<String, Integer> result = new HashMap<>();
        for (String signature : signatures) {
            Method method = new Method(className, signature);
            Integer id = ids.get(method);
            if (id == null) {
                id = methods.size();
                methods.add(method);
                ids.put(method, id);
            }
            result.put(signature, id);
        }
        if (methods.size() > MethodEntry.current.entered.length) {
            publish(segment);
        }
        return result;
    }

    synchronized Segment current() {
        return segment;
    }

    /** Ends the current segment and continues with the given one, which may have been current before. */
    synchronized void switchTo(Segment next) {
        if (next != segment) {
            publish(next);
        }
    }

    /** Brings the hits of all segments up to date, including late writes to segments that have ended. */
    synchronized void collect() {
        releaseUnreachable();
        retired.values().forEach(HitStore::copy);
        copy(new Retired(MethodEntry.current.entered, segment));
    }

    synchronized Method method(int id) {
        return methods.get(id);
    }

    synchronized Map<String, String> digests() {
        return new TreeMap<>(digests);
    }

    synchronized int retainedArrays() {
        releaseUnreachable();
        return retired.size();
    }

    private void publish(Segment owner) {
        releaseUnreachable();
        Hits old = MethodEntry.current;
        retired.put(new PhantomReference<>(old, unreachable), new Retired(old.entered, segment));
        segment = owner;
        MethodEntry.current = new Hits(methods.size() + SPARE);
    }

    private void releaseUnreachable() {
        for (Reference<?> reference = unreachable.poll(); reference != null; reference = unreachable.poll()) {
            copy(retired.remove(reference));
        }
    }

    private static void copy(Retired array) {
        for (int id = 0; id < array.entered.length; id++) {
            if (array.entered[id]) {
                array.segment.entered.set(id);
            }
        }
    }
}
