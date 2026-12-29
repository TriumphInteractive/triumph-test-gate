package com.triumphinteractive.testgate.runtime;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The threads that have a keep window open, and which other thread cannot be a part of one.
 *
 * <p>A window can hand its work to any thread, so what other threads run while it is open belongs to it. Two kinds of
 * threads are busy with something that has a beginning of its own: the thread that runs the test class, and one that
 * handles a request or a scheduled call, see {@link #workStarted}. Nobody hands them a task in the middle of it. What
 * they run belongs to the window of another thread only if that thread can be waiting for it, so its stack is asked.
 *
 * <p>Opening and closing is guarded by the lock of {@link RecorderState}. {@link #target} takes no lock, because every
 * method of the project may call it with any lock of the application: a window that ends at that moment has got what it
 * was waiting for.
 */
final class OpenWindows {

    private static final int MOST = 64;
    /** Methods of the JDK in which a thread waits. */
    private static final Set<String> WAITS = Set.of("park", "parkNanos", "parkUntil", "wait", "wait0", "sleep", "sleep0",
            "sleepNanos", "sleepNanos0");
    /** To ask for a stack takes time. After so many questions, the rest of the work counts for the windows. */
    private static final int QUESTIONS = 10_000;
    /** What a thread is in when it opens or closes a window, or notes a method. */
    private static final Set<String> RECORDER = Set.of(RecorderState.class.getName(), TestGateRecorder.class.getName(),
            ContextLoads.class.getName(), HitStore.class.getName(), MethodEntry.class.getName(),
            OpenWindows.class.getName());
    private static final List<String> JDK = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.");
    private static final List<String> NETWORK = List.of("sun.nio.ch.", "java.net.", "sun.net.", "jdk.internal.net.",
            "sun.security.ssl.");
    /**
     * Drivers of a relational database. They wait for an answer of the database, and that needs nobody else. A store with
     * queues or messages, such as Redis, is none of these: its client can wait for what a request puts there.
     */
    private static final List<String> DATABASES = List.of("org.postgresql.", "com.mysql.", "org.mariadb.", "oracle.jdbc.",
            "oracle.net.", "com.microsoft.sqlserver.", "com.ibm.db2.", "org.h2.", "org.hsqldb.", "org.apache.derby.",
            "org.sqlite.", "com.zaxxer.hikari.");

    /**
     * Something with a beginning of its own that a thread does: how deep the thread is in it, and since when. Only that
     * thread changes it.
     */
    private static final class Work {
        private int depth;
        private long since;
        private int questions;

        private void start() {
            since = System.nanoTime();
            questions = 0;
        }
    }

    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    private final AtomicReferenceArray<Thread> threads = new AtomicReferenceArray<>(MOST);
    private final AtomicLongArray since = new AtomicLongArray(MOST);
    /** No thread is at or above this index. */
    private volatile int end;
    /** Windows of which nobody knows the thread: that of a future, and those for which there is no place. */
    private int unknown;
    private volatile Thread testThread;
    private volatile Work testWork;

    /** The current thread begins to handle a request, or a call that a timer makes. */
    static void workStarted() {
        Work work = WORK.get();
        if (work.depth++ == 0) {
            work.start();
        }
    }

    static void workFinished() {
        Work work = WORK.get();
        if (work.depth > 0) {
            work.depth--;
        }
    }

    /** The current thread runs a test class. */
    void testStarted() {
        Work work = new Work();
        work.start();
        testWork = work;
        testThread = Thread.currentThread();
    }

    void testFinished() {
        testThread = null;
    }

    /** The current thread has opened a window and will close it. */
    void open() {
        for (int i = 0; i < MOST; i++) {
            if (threads.get(i) == null) {
                since.set(i, System.nanoTime());
                threads.set(i, Thread.currentThread());
                if (i >= end) {
                    end = i + 1;
                }
                return;
            }
        }
        unknown++;
    }

    /** The current thread closes its last window. */
    void close() {
        Thread self = Thread.currentThread();
        for (int i = end - 1; i >= 0; i--) {
            if (threads.get(i) == self) {
                threads.set(i, null);
                while (end > 0 && threads.get(end - 1) == null) {
                    end--;
                }
                return;
            }
        }
        closeUnknown();
    }

    void openUnknown() {
        unknown++;
    }

    void closeUnknown() {
        if (unknown > 0) {
            unknown--;
        }
    }

    /** Whether each open window has a thread that can be asked. */
    boolean known() {
        return unknown == 0;
    }

    /**
     * Where a hit of the current thread belongs.
     *
     * @param hits those of the open windows
     * @return the same, or {@link Hits#aside} if the thread does something that is no part of any of them
     */
    Hits target(Hits hits, int id) {
        Hits aside = hits.aside;
        if (aside == null || id >= aside.entered.length) {
            return hits;
        }
        Thread self = Thread.currentThread();
        Work work = self == testThread ? testWork : WORK.get();
        if (self != testThread && work.depth == 0) {
            return hits;
        }
        int count = end;
        for (int i = 0; i < count; i++) {
            if (threads.get(i) == self) {
                return hits;
            }
        }
        // Asked for each call, also of a method that was no part of the window before: the thread may wait by now.
        for (int i = 0; i < count; i++) {
            Thread owner = threads.get(i);
            if (owner != null) {
                boolean later = work.since - since.get(i) >= 0;
                if (work.questions == QUESTIONS || mayWaitFor(owner, later)) {
                    return hits;
                }
                work.questions++;
            }
        }
        return aside;
    }

    /**
     * Whether the thread can be waiting for what the current thread does.
     *
     * @param later the current thread began after the window, so it can be the answer to a call that is about to wait
     */
    static boolean mayWaitFor(Thread owner, boolean later) {
        boolean waiting = owner.getState() != Thread.State.RUNNABLE;
        StackTraceElement[] stack = owner.getStackTrace();
        // The stack shows whether it is parked by now, but not whether it stands before a monitor. Any other state is one
        // of a later moment, and to get the stack can stop the thread too.
        waiting |= owner.getState() == Thread.State.BLOCKED;
        return stack.length == 0 || mayWait(stack, waiting, later);
    }

    /** @param stack the innermost call first */
    static boolean mayWait(StackTraceElement[] stack, boolean waiting, boolean later) {
        boolean network = false;
        boolean parked = false;
        for (StackTraceElement frame : stack) {
            String type = frame.getClassName();
            if (!startsWith(JDK, type)) {
                // A window opens and closes with the lock of the recorder, and nobody gives it a result there.
                if (startsWith(DATABASES, type) || RECORDER.contains(type)) {
                    return false;
                }
                break;
            }
            network |= startsWith(NETWORK, type);
            parked |= WAITS.contains(frame.getMethodName());
        }
        return network || waiting || parked || later && isInClient(stack);
    }

    /** Between the end of a request and the wait for its answer, a client is in its own code for a moment. */
    private static boolean isInClient(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            String type = frame.getClassName();
            if (type.contains("client") || type.contains("Client") || type.startsWith("okhttp3.")
                    || startsWith(NETWORK, type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWith(List<String> prefixes, String name) {
        for (int i = 0; i < prefixes.size(); i++) {
            if (name.startsWith(prefixes.get(i))) {
                return true;
            }
        }
        return false;
    }
}
