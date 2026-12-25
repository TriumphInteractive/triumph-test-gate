package com.triumphinteractive.testgate.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Decides which test classes and boots a segment belongs to. A lock of this class may be held while the lock of
 * {@link HitStore} is taken, never the other way round; {@link #uncertain} takes none, because class loading calls it.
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
    private final Map<String, Integer> openTests = new LinkedHashMap<>();
    private final Set<String> startedTests = new TreeSet<>();
    private final Set<String> contextTests = new TreeSet<>();
    private final List<String> openBoots = new ArrayList<>();
    private final List<String> openCreations = new ArrayList<>();
    private String lastTest;
    private int runningPlans;
    private int boots;
    private int reboots;
    private int evictions;
    private boolean contextUsedInGap;
    private boolean agentAttached;

    RecorderState(String task, ShardFile shard) {
        this.task = task;
        this.shard = shard;
        begin(store.current());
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
        state.write(false);
        Runtime.getRuntime().addShutdownHook(new Thread(state::shutdown, "test-gate-shard"));
        return state;
    }

    HitStore store() {
        return store;
    }

    void uncertain(String reason) {
        uncertain.add(reason);
    }

    synchronized void agentAttached() {
        agentAttached = true;
    }

    synchronized void planStarted() {
        if (!agentAttached) {
            uncertain("The recording agent is not attached");
        }
        if (runningPlans++ > 0) {
            uncertain("Two test plans ran at the same time");
        }
        write(false);
    }

    synchronized void planFinished() {
        runningPlans--;
        write(isIdle());
    }

    synchronized void shutdown() {
        write(isIdle());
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
        if (contextUsedInGap) {
            contextUsedInGap = false;
            contextTests.add(testClass);
        }
        startedTests.add(testClass);
        begin(store.next());
    }

    synchronized void testFinished(String testClass) {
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
            lastTest = testClass;
            begin(store.next());
        }
    }

    synchronized void bootStarted(String contextId) {
        openBoots.add(contextId);
        begin(store.next());
    }

    synchronized void bootFinished(String contextId) {
        if (openBoots.remove(contextId)) {
            begin(store.next());
        } else {
            uncertain("Boot of context " + contextId + " finished but never started");
        }
    }

    synchronized void creationStarted(String contextId) {
        openCreations.add(contextId);
        begin(store.next());
    }

    synchronized void creationFinished(String contextId) {
        if (openCreations.remove(contextId)) {
            begin(store.next());
        } else {
            uncertain("Creation in context " + contextId + " finished but never started");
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
        startedTests.forEach(test -> tests.put(test, new TreeSet<>()));
        int gapFlushes = 0;
        for (Segment segment : segments) {
            if (segment.gap && segment.next != null && !segment.entered.isEmpty()) {
                gapFlushes++;
            }
            segment.entered.stream().mapToObj(store::method).forEach(method -> {
                String className = method.className();
                if (method.signature().equals(INITIALIZER)) {
                    initialized.add(className);
                }
                // JUnit creates the instance and the extensions of a test class just before it reports the start.
                boolean ownOfNext = segment.next != null && isOwn(className, segment.next);
                if (segment.boot || (segment.first && !ownOfNext)) {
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
                Map.entry("uncertain", new TreeSet<>(uncertain)),
                Map.entry("classes", store.digests()),
                Map.entry("boot", boot),
                Map.entry("initialized", initialized),
                Map.entry("tests", tests),
                Map.entry("contextTests", new TreeSet<>(contextTests)),
                Map.entry("stats", Map.of(
                        "boots", boots,
                        "evictions", evictions,
                        "reboots", reboots,
                        "gapFlushes", gapFlushes,
                        "millis", (System.nanoTime() - startNanos) / 1_000_000)));
    }

    private void begin(Segment segment) {
        segments.add(segment);
        segment.boot = !openBoots.isEmpty() || !openCreations.isEmpty();
        if (!openBoots.isEmpty()) {
            // The boot of a context is no part of a test class; what a context creates later may be.
            return;
        }
        if (!openTests.isEmpty()) {
            segment.tests.addAll(openTests.keySet());
        } else {
            segment.gap = true;
            openGaps.add(segment);
            if (lastTest == null) {
                segment.first = true;
            } else {
                segment.tests.add(lastTest);
            }
        }
    }

    private boolean isIdle() {
        return runningPlans == 0 && openTests.isEmpty() && openBoots.isEmpty();
    }

    private void write(boolean complete) {
        if (shard == null) {
            return;
        }
        try {
            shard.write(ShardJson.write(toShard(complete)));
        } catch (Throwable e) {
            uncertain("The shard could not be written: " + e);
            System.err.println("Test Gate: the shard could not be written: " + e);
            shard.invalidate();
        }
    }

    private static boolean isOwn(String className, String testClass) {
        String own = testClass.replace('.', '/');
        return className.startsWith(own) && (className.length() == own.length() || className.charAt(own.length()) == '$');
    }
}
