package com.triumphinteractive.testgate.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Decides which test classes and boots a segment belongs to.
 *
 * <p><b>Concurrency.</b> All mutable recording state of this class is guarded by its intrinsic lock. This lock may be
 * held while the lock of {@link HitStore} is taken, never the other way round; {@link ContextLoads} may call this class
 * while holding its own lock (in {@code startKeep}), never the reverse. {@link #uncertain} takes no lock because class
 * loading calls it. Completion actions registered on a {@code CompletableFuture} call only {@link #keepFinished} on
 * whichever thread completes the future, without holding any lock of {@link ContextLoads}.
 */
final class RecorderState {

    private static final String INITIALIZER = "<clinit>()V";

    private final HitStore store = new HitStore();
    private final String task;
    private final ShardFile shard;
    private final long startNanos = System.nanoTime();
    private final Set<String> uncertain = new ConcurrentSkipListSet<>();

    private final List<Segment> segments = new ArrayList<>();
    private final List<Segment> openGaps = new ArrayList<>();
    /** The segments that can still get hits. Many windows of the same kind need only one of them. */
    private final Map<Credit, Segment> reusable = new HashMap<>();
    private final Map<String, Integer> openTests = new LinkedHashMap<>();
    /** Those of the open test classes that are suites. */
    private final Set<String> openSuites = new HashSet<>();
    private final Set<String> startedTests = new TreeSet<>();
    private final Set<String> contextTests = new TreeSet<>();
    private final List<String> openBoots = new ArrayList<>();
    /** The container of each open keep window that has one. */
    private final List<String> openKeeps = new ArrayList<>();
    /** The open windows of callbacks, and those of objects that nothing sees end. */
    private int openCallbacks;
    private int openObjects;
    /**
     * The test classes before a callback window that was still open when the next test class started, whether it
     * began in such a class or in the gap after it: kept as a conservative union until {@link #openCallbacks} returns
     * to zero. Empty in the steady state. This is decided when a test class starts, and not at the window, so that a
     * window between two test classes costs no more than one inside of a test class.
     */
    private final Set<String> carriedCallbackOpeners = new HashSet<>();
    /** Whether a callback window that is open began before the first test class: it belongs to no test class. */
    private boolean callbackFromTheStart;
    /**
     * The segment of each combination of these two kinds of windows, as long as nothing else changes. Such windows open
     * and close for every call of a callback, so their switch must cost nothing.
     */
    private final Segment[] known = new Segment[4];
    /**
     * The containers that no test class has outlived yet, with the segments that wait for their fate. Destroyed before
     * a test class ends, a container was made by that class for itself. Every other one is kept: by a context cache, by
     * a static field, by whatever.
     */
    private final Map<String, List<Segment>> fresh = new HashMap<>();
    /** The containers that nothing hands out, so that any test class may read them: of these, the fresh ones. */
    private final Set<String> freshForAll = new HashSet<>();
    /** Of these, the ones that are kept and have not been destroyed. While there is one, every test class is a user. */
    private final Set<String> keptForAll = new HashSet<>();
    /** Segments that get no more hits, until the store is told after the next switch. */
    private final List<Segment> closing = new ArrayList<>();
    /** The segment that gets the hits now. */
    private Segment running;
    private String lastTest;
    private int runningPlans;
    private int boots;
    private int reboots;
    private int evictions;
    private boolean contextUsedInGap;
    private boolean agentAttached;
    /** The shard of the last plan is complete, and no other plan has begun. */
    private boolean finished;

    /** What a segment is credited to, apart from the test class that ends a gap. */
    private record Credit(boolean boot, boolean gap, Set<String> tests, Set<String> fresh, boolean callbacks,
            Set<String> callbackOpeners, boolean usedIfEntered) {
    }

    RecorderState(String task, ShardFile shard) {
        this.task = task;
        this.shard = shard;
        begin();
    }

    /** Creates the recorder of this JVM from the system properties. */
    static RecorderState start() {
        String task = System.getProperty("testgate.task");
        String directory = System.getProperty("testgate.shards");
        RecorderState state = new RecorderState(task == null ? "" : task,
                directory == null ? null : new ShardFile(Path.of(directory), ProcessHandle.current().pid()));
        if (task == null) {
            state.uncertain("The system property testgate.task is missing");
        }
        if (directory == null) {
            System.err.println("Test Gate: testgate.shards is missing, the recording is lost");
        }
        // A JVM that dies without running the shutdown hook leaves this incomplete shard behind.
        print(state.write(false));
        Runtime.getRuntime().addShutdownHook(new Thread(state::shutdown, "test-gate-shard"));
        return state;
    }

    HitStore store() {
        return store;
    }

    synchronized int segments() {
        return segments.size();
    }

    void uncertain(String reason) {
        uncertain.add(reason);
    }

    /** Uncertain only if what runs now turns out to belong to the boot set. */
    synchronized void uncertainIfKept(String reason) {
        running.doubts.add(reason);
    }

    synchronized void agentAttached() {
        agentAttached = true;
    }

    void planStarted() {
        String note;
        synchronized (this) {
            if (!agentAttached) {
                uncertain("The recording agent is not attached");
            }
            if (runningPlans++ > 0) {
                uncertain("Two test plans ran at the same time");
            }
            finished = false;
            note = write(false);
        }
        print(note);
    }

    void planFinished() {
        String note;
        synchronized (this) {
            runningPlans--;
            finished = isIdle();
            note = write(finished);
        }
        print(note);
    }

    /**
     * Every test has its result when the last plan has finished. What the JVM does after that, for example the hooks
     * that close contexts while this one runs, would change the shard by chance.
     */
    void shutdown() {
        String note = null;
        synchronized (this) {
            if (!finished) {
                note = write(isIdle());
            }
        }
        print(note);
    }

    /** Never with the lock: the stream belongs to the build. */
    private static void print(String note) {
        if (note != null) {
            System.err.println(note);
        }
    }

    /** The same for the class of a suite, which stays the test class for all that its members do. */
    synchronized void suiteStarted(String suiteClass) {
        openSuites.add(suiteClass);
        testStarted(suiteClass);
    }

    /**
     * An initializer of the test class runs, before the platform says that the class starts. If a suite is running,
     * the class is a member of it: the engine of the suites and the others run one after the other.
     *
     * @return the test class that the initializer belongs to, for the call of {@link #testFinished}
     */
    synchronized String initializerStarted(String testClass) {
        String owner = openSuites.size() == 1 ? openSuites.iterator().next() : testClass;
        testStarted(owner);
        return owner;
    }

    synchronized void testStarted(String testClass) {
        if (openTests.merge(testClass, 1, Integer::sum) > 1) {
            return;
        }
        if (openTests.size() > 1) {
            uncertain("Test classes overlapped: " + String.join(", ", new TreeSet<>(openTests.keySet())));
        }
        if (!openBoots.isEmpty()) {
            uncertain("Test class " + testClass + " started while a context booted");
        }
        for (Segment gap : openGaps) {
            gap.next = testClass;
        }
        openGaps.clear();
        forget(Credit::gap);
        if (contextUsedInGap || !keptForAll.isEmpty()) {
            contextUsedInGap = false;
            contextTests.add(testClass);
        }
        if (openCallbacks > 0 && openTests.size() == 1) {
            // A window outlives the test class before, or the gap. Until now its segments had that class as their own.
            if (lastTest == null) {
                callbackFromTheStart = true;
            } else {
                carriedCallbackOpeners.add(lastTest);
            }
        }
        startedTests.add(testClass);
        begin();
    }

    void testFinished(String testClass) {
        print(finished(testClass));
    }

    /** @return a note for the build, or null */
    private synchronized String finished(String testClass) {
        String note = null;
        Integer depth = openTests.get(testClass);
        if (depth == null) {
            uncertain("Test class " + testClass + " finished but never started");
        } else if (depth > 1) {
            openTests.put(testClass, depth - 1);
        } else {
            if (!openBoots.isEmpty()) {
                uncertain("Test class " + testClass + " finished while a context booted");
            }
            openTests.remove(testClass);
            openSuites.remove(testClass);
            // Whatever lives on now is there for the test classes that follow.
            int readByAll = keptForAll.size();
            List.copyOf(fresh.keySet()).forEach(container -> settle(container, true));
            if (keptForAll.size() > readByAll) {
                // Not uncertain, but it costs: the callbacks of the later test classes go to the boot set.
                note = "Test Gate: a bean factory or an application context that was made during test class "
                        + testClass + " was not destroyed when the class ended. Nothing says who reads it, so every "
                        + "test class after it counts as a user of what is kept";
            }
            forget(credit -> credit.tests.contains(testClass));
            lastTest = testClass;
            begin();
        }
        return note;
    }

    synchronized void bootStarted(String contextId) {
        openBoots.add(contextId);
        begin();
    }

    synchronized void bootFinished(String contextId) {
        if (openBoots.remove(contextId)) {
            begin();
        } else {
            uncertain("Boot of context " + contextId + " finished but never started");
        }
    }

    /** Must come before the first window of the container. A container that is not announced counts as kept. */
    synchronized void containerStarted(String container, boolean handedOut) {
        fresh.put(container, new ArrayList<>());
        if (!handedOut) {
            freshForAll.add(container);
        }
    }

    synchronized void containerDestroyed(String container) {
        keptForAll.remove(container);
        if (fresh.containsKey(container)) {
            settle(container, false);
            begin();
        }
    }

    /**
     * The first container ends when the second one does. Without a second one, or with one whose fate is known already,
     * nothing will say when it ends, so it is kept. The end of a window of the first container must follow.
     */
    synchronized void containerFollows(String container, String other) {
        if (!fresh.containsKey(container)) {
            return;
        }
        if (other != null && !fresh.containsKey(other)) {
            // The second one is kept, and it says when both end.
            freshForAll.remove(container);
        }
        if (other == null || !fresh.containsKey(other)) {
            settle(container, true);
            return;
        }
        if (freshForAll.remove(container)) {
            freshForAll.add(other);
        }
        Arrays.fill(known, null);
        for (Segment segment : fresh.remove(container)) {
            segment.fresh.remove(container);
            if (segment.fresh.add(other)) {
                fresh.get(other).add(segment);
            }
            // It has another credit now. The window of the first container is about to end, so it is not needed again.
            reusable.values().remove(segment);
            closing.add(segment);
        }
    }

    synchronized void keepStarted(String container) {
        if (BootRecorder.CALLBACKS.equals(container)) {
            if (openCallbacks++ == 0) {
                toggle();
            }
        } else if (BootRecorder.KEPT.equals(container)) {
            if (openObjects++ == 0) {
                toggle();
            }
        } else {
            openKeeps.add(container);
            begin();
        }
    }

    synchronized void keepFinished(String container) {
        if (BootRecorder.CALLBACKS.equals(container) && openCallbacks > 0) {
            if (--openCallbacks == 0) {
                boolean hadCarried = callbackFromTheStart || !carriedCallbackOpeners.isEmpty();
                callbackFromTheStart = false;
                carriedCallbackOpeners.clear();
                if (hadCarried) {
                    begin();
                } else {
                    toggle();
                }
            }
        } else if (BootRecorder.KEPT.equals(container) && openObjects > 0) {
            if (--openObjects == 0) {
                toggle();
            }
        } else if (openKeeps.remove(container)) {
            begin();
        } else {
            uncertain("A window of container " + container + " finished but never started");
        }
    }

    synchronized void contextBooted() {
        boots++;
    }

    synchronized void contextRebooted() {
        reboots++;
    }

    synchronized void contextEvicted() {
        evictions++;
    }

    synchronized void contextUsed() {
        if (openTests.isEmpty()) {
            contextUsedInGap = true;
            if (lastTest != null) {
                contextTests.add(lastTest);
            }
        }
        contextTests.addAll(openTests.keySet());
    }

    synchronized Map<String, Object> toShard(boolean complete) {
        store.collect();
        Map<String, Set<String>> boot = new TreeMap<>();
        Map<String, Set<String>> tests = new TreeMap<>();
        Set<String> initialized = new TreeSet<>();
        Set<String> contextUsers = new TreeSet<>(contextTests);
        Set<String> reasons = new TreeSet<>(uncertain);
        startedTests.forEach(test -> tests.put(test, new TreeSet<>()));
        for (Segment segment : segments) {
            // A container that nothing has destroyed so far counts as kept.
            if (!segment.fresh.isEmpty() || (segment.usedIfEntered && !segment.entered.isEmpty())) {
                contextUsers.addAll(users(segment));
            }
        }
        int gapFlushes = 0;
        for (Segment segment : segments) {
            if (segment.gap && segment.next != null && !segment.entered.isEmpty()) {
                gapFlushes++;
            }
            // A library that a context user calls may live as long as the context.
            boolean inBoot = segment.boot || !segment.fresh.isEmpty()
                    || (segment.callbacks && (!Collections.disjoint(users(segment), contextUsers)
                            || !Collections.disjoint(segment.callbackOpeners, contextUsers)));
            if (inBoot || segment.first) {
                reasons.addAll(segment.doubts);
            }
            segment.entered.stream().mapToObj(store::method).forEach(method -> {
                String className = method.className();
                if (method.signature().equals(INITIALIZER)) {
                    initialized.add(className);
                }
                // JUnit creates the instance and the extensions of a test class just before it reports the start.
                boolean ownOfNext = segment.next != null && isOwn(className, segment.next);
                if (inBoot || (segment.first && !ownOfNext)) {
                    boot.computeIfAbsent(className, key -> new TreeSet<>()).add(method.signature());
                }
                if (segment.next != null) {
                    tests.get(segment.next).add(className);
                }
                if (!ownOfNext) {
                    segment.tests.forEach(test -> tests.get(test).add(className));
                }
            });
        }
        return Map.ofEntries(
                Map.entry("schemaVersion", 1),
                Map.entry("task", task),
                Map.entry("complete", complete),
                Map.entry("uncertain", reasons),
                Map.entry("classes", store.digests()),
                Map.entry("boot", boot),
                Map.entry("initialized", initialized),
                Map.entry("tests", tests),
                Map.entry("contextTests", contextUsers),
                Map.entry("stats", Map.of(
                        "boots", boots,
                        "evictions", evictions,
                        "reboots", reboots,
                        "gapFlushes", gapFlushes,
                        "millis", (System.nanoTime() - startNanos) / 1_000_000)));
    }

    /** Ends the running segment and continues with the one for what is open now. */
    private void begin() {
        Arrays.fill(known, null);
        resume();
    }

    /** The same after nothing but the begin or the end of a window of a callback or of an object. */
    private void toggle() {
        Segment segment = known[combination()];
        if (segment == null) {
            resume();
        } else {
            store.switchTo(segment);
            running = segment;
        }
    }

    private int combination() {
        return (openCallbacks > 0 ? 1 : 0) | (openObjects > 0 ? 2 : 0);
    }

    private void resume() {
        // The boot of a context is no part of a test class; what a container makes later may be.
        boolean credited = openBoots.isEmpty();
        Set<String> containers = new HashSet<>(openKeeps);
        boolean callbacks = openCallbacks > 0;
        boolean object = openObjects > 0;
        boolean kept = !fresh.keySet().containsAll(containers);
        boolean boot = !credited || kept || object || (callbacks && callbackFromTheStart);
        Set<String> waiting = boot ? Set.of() : Set.copyOf(containers);
        boolean callbackCredit = !boot && callbacks;
        Set<String> openers = callbackCredit && !carriedCallbackOpeners.isEmpty()
                ? Set.copyOf(carriedCallbackOpeners) : Set.of();
        // Nothing says who else uses what an object keeps, so only what ran in the window tells that it was used.
        boolean usedIfEntered = credited && !kept && object;
        boolean gap = credited && openTests.isEmpty();
        Set<String> tests = !credited ? Set.of()
                : !gap ? Set.copyOf(openTests.keySet()) : lastTest == null ? Set.of() : Set.of(lastTest);
        if (credited && kept) {
            // Also a test class that starts while the window is open.
            contextUsed();
        }
        Segment current = reusable.computeIfAbsent(new Credit(boot, gap, tests, waiting, callbackCredit, openers,
                usedIfEntered), credit -> {
            Segment segment = segments.isEmpty() ? store.current() : new Segment();
            segment.boot = boot;
            segment.callbacks = credit.callbacks;
            segment.callbackOpeners.addAll(credit.callbackOpeners);
            segment.usedIfEntered = usedIfEntered;
            segment.gap = gap;
            segment.first = gap && lastTest == null;
            segment.tests.addAll(tests);
            segment.fresh.addAll(waiting);
            waiting.forEach(container -> fresh.get(container).add(segment));
            segments.add(segment);
            if (gap) {
                openGaps.add(segment);
            }
            return segment;
        });
        store.switchTo(current);
        running = current;
        known[combination()] = current;
        closing.forEach(store::close);
        closing.clear();
    }

    /** The segments of these credits get no more hits. {@link #begin} must follow. */
    private void forget(Predicate<Credit> credits) {
        Arrays.fill(known, null);
        reusable.entrySet().removeIf(entry -> credits.test(entry.getKey()) && closing.add(entry.getValue()));
    }

    /** The fate of a container is known, and with it what its segments are. {@link #begin} must follow. */
    private void settle(String container, boolean kept) {
        Arrays.fill(known, null);
        if (freshForAll.remove(container) && kept) {
            keptForAll.add(container);
            contextTests.addAll(openTests.keySet());
        }
        for (Segment segment : fresh.remove(container)) {
            segment.fresh.remove(container);
            if (kept) {
                segment.boot = true;
                segment.fresh.forEach(other -> fresh.get(other).remove(segment));
                segment.fresh.clear();
                contextTests.addAll(users(segment));
                contextUsedInGap |= openGaps.contains(segment);
            }
            if (segment.fresh.isEmpty()) {
                join(segment);
            }
        }
    }

    /** Many containers come and go in a test class. Their segments become one, so that their number stays small. */
    private void join(Segment segment) {
        reusable.values().remove(segment);
        boolean callbackCredit = !segment.boot && segment.callbacks;
        Segment same = segment.gap ? null
                : reusable.putIfAbsent(new Credit(segment.boot, false, Set.copyOf(segment.tests), Set.of(),
                        callbackCredit, callbackCredit ? Set.copyOf(segment.callbackOpeners) : Set.of(), false),
                        segment);
        if (same != null) {
            store.merge(segment, same);
            same.doubts.addAll(segment.doubts);
            segments.remove(segment);
        }
        if (same != null || segment.gap) {
            closing.add(segment);
        }
    }

    private static Set<String> users(Segment segment) {
        Set<String> users = new TreeSet<>(segment.tests);
        if (segment.next != null) {
            users.add(segment.next);
        }
        return users;
    }

    private boolean isIdle() {
        return runningPlans == 0 && openTests.isEmpty() && openBoots.isEmpty();
    }

    /** @return a note for the build, or null */
    private String write(boolean complete) {
        if (shard == null) {
            return null;
        }
        try {
            shard.write(ShardJson.write(toShard(complete)));
            return null;
        } catch (Throwable e) {
            uncertain("The shard could not be written: " + Failures.text(e));
            String more = shard.invalidate();
            return "Test Gate: the shard could not be written: " + Failures.text(e)
                    + (more == null ? "" : System.lineSeparator() + more);
        }
    }

    private static boolean isOwn(String className, String testClass) {
        String own = testClass.replace('.', '/');
        return className.startsWith(own) && (className.length() == own.length() || className.charAt(own.length()) == '$');
    }
}
