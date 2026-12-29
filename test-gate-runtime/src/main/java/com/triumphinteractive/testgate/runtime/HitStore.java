package com.triumphinteractive.testgate.runtime;

import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Method ids and the hit arrays of all segments.
 *
 * <p>Each segment has an array of its own, which is published while the segment is the current one. A segment that pauses
 * keeps its array for the next time, so that windows that open and close all the time cost no memory, and a switch
 * between two segments that have paused before creates no object. Another thread may
 * have read an array just before the switch and write to it later; that hit then belongs to the segment of the array. An
 * array that is not needed any more is therefore kept until its {@link Hits} is unreachable: then no thread can write to
 * it.
 *
 * <p>Invariant: every published array has room for every id that was handed out before.
 */
final class HitStore {

    private static final int SPARE = 4096;

    /** @param version of another version of the class, which a test compiled: see {@link #registerVersion} */
    record Method(String className, String signature, boolean version) {
    }

    private record Retired(boolean[] entered, Segment segment) {
    }

    private final Map<String, String> digests = new TreeMap<>();
    private final Map<Method, Integer> ids = new HashMap<>();
    private final List<Method> methods = new ArrayList<>();
    /** The segments that have paused and have not ended. */
    private final List<Segment> pausing = new ArrayList<>();
    private final Map<Reference<Hits>, Retired> retired = new HashMap<>();
    private final ReferenceQueue<Hits> unreachable = new ReferenceQueue<>();
    private Segment segment = new Segment();
    /** The segment for threads that have nothing to do with the windows of the current one, or null. */
    private Segment aside;
    /** What went to earlier segments aside while the windows of now were open. */
    private final BitSet asideBefore = new BitSet();
    private OpenWindows windows;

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
        return register(className, digest, signatures, mayChange, false);
    }

    /**
     * The same for another version of a class that something compiled at run time, and notes that it happened now. Its
     * methods have ids of their own: who enters one uses the version, also long after it was defined.
     */
    synchronized Map<String, Integer> registerVersion(String className, String digest, Collection<String> signatures) {
        owner(segment).versions.add(className);
        return register(className, digest, signatures, false, true);
    }

    /** The classes of which another version was defined in the segment, or ran in it. {@link #collect} comes first. */
    synchronized Set<String> versions(Segment of) {
        Set<String> result = new TreeSet<>(of.versions);
        of.entered.stream().mapToObj(methods::get).filter(Method::version)
                .forEach(method -> result.add(method.className));
        return result;
    }

    private Map<String, Integer> register(String className, String digest, Collection<String> signatures,
            boolean mayChange, boolean version) {
        String known = digests.putIfAbsent(className, digest);
        if (known != null && !known.equals(digest) && !mayChange) {
            throw new IllegalStateException("loaded with two different contents");
        }
        Map<String, Integer> result = new HashMap<>();
        for (String signature : signatures) {
            Method method = new Method(className, signature, version);
            Integer id = ids.get(method);
            if (id == null) {
                id = methods.size();
                methods.add(method);
                ids.put(method, id);
            }
            result.put(signature, id);
        }
        if (methods.size() > MethodEntry.current.entered.length) {
            retire(MethodEntry.current, segment);
            publish(new Hits(methods.size() + SPARE));
        } else if (aside != null && methods.size() > aside.paused.entered.length) {
            publish(MethodEntry.current);
        }
        return result;
    }

    synchronized Segment current() {
        return segment;
    }

    /** Pauses the current segment and continues with the given one, which may have been current before. */
    synchronized void switchTo(Segment next) {
        switchTo(next, null, null);
    }

    /**
     * The same, with another segment for the hits that the open windows say are none of theirs.
     *
     * @param nextAside a segment that is not the next one, or null
     */
    synchronized void switchTo(Segment next, Segment nextAside, OpenWindows open) {
        if (next == segment && nextAside == aside) {
            return;
        }
        aside = nextAside == next ? null : nextAside;
        windows = aside == null ? null : open;
        if (next == segment) {
            publish(MethodEntry.current);
            return;
        }
        pause(segment, MethodEntry.current);
        segment = next;
        Hits hits = next.paused;
        next.paused = null;
        if (hits != null && hits.entered.length < methods.size()) {
            retire(hits, next);
            hits = null;
        }
        publish(hits != null ? hits : new Hits(methods.size() + SPARE));
    }

    private void pause(Segment pausedSegment, Hits hits) {
        pausedSegment.paused = hits;
        if (!pausedSegment.listed) {
            pausedSegment.listed = true;
            pausing.add(pausedSegment);
        }
    }

    /** The segment aside pauses in the usual way, and other threads write to its array meanwhile. */
    private void publish(Hits hits) {
        if (aside != null && (aside.paused == null || aside.paused.entered.length < methods.size())) {
            if (aside.paused != null) {
                retire(aside.paused, aside);
            }
            Hits larger = new Hits(methods.size() + SPARE);
            if (aside.paused != null) {
                // For join, which looks only at the last array.
                System.arraycopy(aside.paused.entered, 0, larger.entered, 0, aside.paused.entered.length);
            }
            pause(aside, larger);
        }
        hits.windows = windows;
        hits.aside = aside == null ? null : aside.paused;
        MethodEntry.current = hits;
    }

    /** Another segment aside follows, and the windows stay open. */
    synchronized void asideEnds(Segment ended) {
        if (ended.paused != null) {
            boolean[] entered = ended.paused.entered;
            for (int id = 0; id < entered.length; id++) {
                if (entered[id]) {
                    asideBefore.set(id);
                }
            }
        }
    }

    synchronized void windowsEnd() {
        asideBefore.clear();
    }

    /** What went aside belongs to the current segment too. */
    synchronized void join(Segment lastAside) {
        if (lastAside != null) {
            asideEnds(lastAside);
        }
        boolean[] entered = MethodEntry.current.entered;
        for (int id = asideBefore.nextSetBit(0); id >= 0; id = asideBefore.nextSetBit(id + 1)) {
            if (id < entered.length) {
                entered[id] = true;
            } else {
                segment.entered.set(id);
            }
        }
    }

    /** The segment will not be current again. */
    synchronized void close(Segment closed) {
        if (closed == segment) {
            throw new IllegalStateException("The current segment cannot end");
        }
        Hits hits = closed.paused;
        closed.paused = null;
        if (closed.listed) {
            closed.listed = false;
            pausing.remove(closed);
        }
        if (hits != null) {
            retire(hits, closed);
        }
    }

    /** From now on, the hits of the first segment are those of the second one. */
    synchronized void merge(Segment from, Segment into) {
        into.entered.or(from.entered);
        from.entered.clear();
        into.versions.addAll(from.versions);
        from.versions.clear();
        from.joined = into;
    }

    /** Brings the hits of all segments up to date, including late writes to segments that have ended. */
    synchronized void collect() {
        releaseUnreachable();
        retired.values().forEach(HitStore::copy);
        for (Segment owner : pausing) {
            if (owner.paused != null) {
                copy(new Retired(owner.paused.entered, owner));
            }
        }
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

    private void retire(Hits hits, Segment owner) {
        releaseUnreachable();
        retired.put(new PhantomReference<>(hits, unreachable), new Retired(hits.entered, owner));
    }

    private void releaseUnreachable() {
        for (Reference<?> reference = unreachable.poll(); reference != null; reference = unreachable.poll()) {
            copy(retired.remove(reference));
        }
    }

    private static Segment owner(Segment segment) {
        Segment owner = segment;
        while (owner.joined != null) {
            owner = owner.joined;
        }
        return owner;
    }

    private static void copy(Retired array) {
        Segment owner = owner(array.segment);
        for (int id = 0; id < array.entered.length; id++) {
            if (array.entered[id]) {
                owner.entered.set(id);
            }
        }
    }
}
