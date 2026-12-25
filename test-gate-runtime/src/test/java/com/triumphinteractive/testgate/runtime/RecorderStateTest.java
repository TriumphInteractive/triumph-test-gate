package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.triumphinteractive.testgate.core.json.CanonicalJson;

class RecorderStateTest {

    @TempDir
    Path directory;

    private final RecorderState state = new RecorderState(":test", null);
    private final TestGateRecorder recorder = new TestGateRecorder(state);

    @Test
    void hitsBelongToTheRunningTestClass() {
        recorder.testStarted("a.One");
        run("a/X");
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        run("a/Y");
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        run("a/Y");
        recorder.testFinished("a.Two");

        assertEquals(Map.of("a.One", Set.of("a/X", "a/Y"), "a.Two", Set.of("a/Y")), shard().get("tests"));
        assertEquals(Map.of(), shard().get("boot"));
        assertEquals(Set.of(), shard().get("uncertain"));
    }

    @Test
    void hitsBetweenTestClassesBelongToBothNeighbors() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        run("a/Background");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");
        run("a/Late");

        assertEquals(Map.of("a.One", Set.of("a/Background"), "a.Two", Set.of("a/Background", "a/Late")),
                shard().get("tests"));
        assertEquals(1, stats().get("gapFlushes"));
    }

    @Test
    void hitsBeforeTheFirstTestClassBelongToTheBootSetAndToThatClass() {
        run("a/Setup");
        run("a/One");
        run("a/One$Extension");
        run("a/OneMore");
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Setup", Set.of("run()V"), "a/OneMore", Set.of("run()V")), shard().get("boot"));
        assertEquals(Map.of("a.One", Set.of("a/Setup", "a/One", "a/One$Extension", "a/OneMore")), shard().get("tests"));
    }

    @Test
    void aTestClassPreparedInAGapDoesNotBelongToItsPredecessor() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        run("a/Two");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");

        assertEquals(Map.of("a.One", Set.of(), "a.Two", Set.of("a/Two")), shard().get("tests"));
    }

    @Test
    void aBootWindowInterruptsTheTestClass() {
        recorder.testStarted("a.One");
        run("a/Before");
        recorder.bootStarted("child");
        run("a/Child");
        recorder.bootStarted("parent");
        run("a/Parent");
        recorder.bootFinished("parent");
        run("a/Child");
        recorder.bootFinished("child");
        run("a/After");
        recorder.contextUsed();
        recorder.bootStarted("child");
        recorder.bootFinished("child");
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Child", Set.of("run()V"), "a/Parent", Set.of("run()V")), shard().get("boot"));
        assertEquals(Map.of("a.One", Set.of("a/Before", "a/After")), shard().get("tests"));
        assertEquals(Set.of("a.One"), shard().get("contextTests"));
        assertEquals(0, stats().get("boots"));
    }

    @Test
    void statisticsCountWhatIsReported() {
        recorder.contextBooted();
        recorder.contextBooted();
        recorder.contextBooted();
        recorder.contextRebooted();
        recorder.contextRebooted();
        recorder.contextEvicted();

        assertEquals(List.of(3, 2, 1), List.of(stats().get("boots"), stats().get("reboots"), stats().get("evictions")));
    }

    @Test
    void aContextUsedBetweenTestClassesCountsForBothNeighbors() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");
        recorder.contextUsed();
        recorder.testStarted("a.Three");
        recorder.testFinished("a.Three");
        recorder.testStarted("a.Four");
        recorder.testFinished("a.Four");

        assertEquals(Set.of("a.Two", "a.Three"), shard().get("contextTests"));
    }

    @Test
    void aBootBetweenTestClassesKeepsTheGapsForBothNeighbors() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        run("a/GapBefore");
        recorder.bootStarted("x");
        run("a/Boot");
        recorder.bootFinished("x");
        run("a/GapAfter");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");

        assertEquals(Set.of("a/Boot"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/GapBefore", "a/GapAfter"), "a.Two", Set.of("a/GapBefore", "a/GapAfter")),
                shard().get("tests"));
    }

    @Test
    void aLateCreationBelongsToTheBootSetAndToItsTestClass() {
        recorder.testStarted("a.One");
        run("a/Before");
        recorder.creationStarted("x");
        run("a/Made");
        recorder.creationFinished("x");
        run("a/After");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Made"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Before", "a/Made", "a/After")), shard().get("tests"));
    }

    /** A thread in the background may make a shared context create a bean at any time. */
    @Test
    void aLateCreationMayOverlapTestClasses() {
        recorder.testStarted("a.One");
        recorder.creationStarted("x");
        run("a/InOne");
        recorder.testFinished("a.One");
        run("a/Between");
        recorder.testStarted("a.Two");
        run("a/InTwo");
        recorder.creationFinished("x");
        run("a/After");
        recorder.testFinished("a.Two");

        assertEquals(Set.of("a/InOne", "a/Between", "a/InTwo"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/InOne", "a/Between"), "a.Two", Set.of("a/Between", "a/InTwo", "a/After")),
                shard().get("tests"));
        assertEquals(Set.of(), uncertain());
    }

    @Test
    void aBootDuringALateCreationBelongsToTheBootSetOnly() {
        recorder.testStarted("a.One");
        recorder.creationStarted("x");
        recorder.bootStarted("y");
        run("a/Boot");
        recorder.bootFinished("y");
        recorder.creationFinished("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Boot"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of()), shard().get("tests"));
    }

    /** Otherwise a test that asks a context in a loop for something that it does not keep would fill the memory. */
    @Test
    void manyWindowsNeedFewSegments() {
        recorder.testStarted("a.One");
        for (int i = 0; i < 1000; i++) {
            recorder.creationStarted("x");
            run("a/Made");
            recorder.creationFinished("x");
            run("a/Test");
            recorder.bootStarted("y");
            run("a/Boot");
            recorder.bootFinished("y");
        }
        recorder.testFinished("a.One");
        for (int i = 0; i < 1000; i++) {
            recorder.creationStarted("x");
            run("a/Between");
            recorder.creationFinished("x");
        }
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");

        assertTrue(state.segments() < 10, "segments: " + state.segments());
        assertEquals(Set.of("a/Made", "a/Boot", "a/Between"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made", "a/Test", "a/Between"), "a.Two", Set.of("a/Between")),
                shard().get("tests"));
    }

    @Test
    void initializersAreListedWhereverTheyRan() {
        int id = state.store().register("a/X", "1", List.of("<clinit>()V"), false).get("<clinit>()V");
        recorder.testStarted("a.One");
        MethodEntry.hit(id);
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/X"), shard().get("initialized"));
    }

    @Test
    void misuseMakesTheRecordingUncertain() {
        recorder.testFinished("a.One");
        assertEquals(1, uncertain().size());
        recorder.bootFinished("x");
        assertEquals(2, uncertain().size());
        recorder.creationFinished("x");
        assertEquals(3, uncertain().size());
        recorder.testStarted("a.One");
        recorder.testStarted("a.Two");
        assertTrue(uncertain().contains("Test classes overlapped: a.One, a.Two"), uncertain().toString());
        recorder.testStarted(null);
        assertEquals(5, uncertain().size(), uncertain().toString());
        assertTrue(uncertain().stream().anyMatch(reason -> reason.startsWith("Internal error")));
    }

    @Test
    void aDisabledRecorderAcceptsEveryCall() {
        TestGateRecorder disabled = TestGateRecorder.current();
        assertFalse(disabled.enabled());
        disabled.testStarted(null);
        disabled.bootStarted("x");
        disabled.uncertain(null);
        disabled.planFinished();
    }

    /** The recorder may switch segments between the two steps of another thread's hit. */
    @Test
    void aLateWriteBelongsToTheSegmentItBeganIn() {
        int id = id("a/X");
        recorder.testStarted("a.One");
        Hits held = MethodEntry.current;
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");
        shard();
        held.entered[id] = true;

        assertEquals(Map.of("a.One", Set.of("a/X"), "a.Two", Set.of()), shard().get("tests"));
    }

    @Test
    void arraysAreFreedOnceNoThreadCanWriteToThem() throws InterruptedException {
        recorder.testStarted("a.One");
        run("a/X");
        recorder.testFinished("a.One");
        for (int i = 0; i < 100 && state.store().retainedArrays() > 0; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertEquals(0, state.store().retainedArrays());
        assertEquals(Map.of("a.One", Set.of("a/X")), shard().get("tests"));
    }

    @Test
    void noHitIsLostWhileSegmentsSwitchAndArraysGrow() throws InterruptedException {
        int threads = 4;
        int perThread = 50_000;
        CountDownLatch started = new CountDownLatch(threads);
        Thread[] workers = IntStream.range(0, threads).mapToObj(thread -> new Thread(() -> {
            started.countDown();
            for (int i = 0; i < perThread; i++) {
                MethodEntry.hit(id("a/T" + thread + "x" + i));
            }
        })).toArray(Thread[]::new);
        List<Segment> segments = new java.util.ArrayList<>(List.of(state.store().current()));
        for (Thread worker : workers) {
            worker.start();
        }
        started.await();
        for (int i = 0; IntStream.range(0, threads).anyMatch(thread -> workers[thread].isAlive()); i++) {
            Segment next = new Segment();
            state.store().switchTo(next);
            segments.add(next);
            Thread.sleep(1);
        }
        state.store().collect();
        BitSet all = new BitSet();
        segments.forEach(segment -> all.or(segment.entered));
        assertTrue(segments.size() > 3, "segments: " + segments.size());
        assertEquals(threads * perThread, all.cardinality());
    }

    @Test
    void theShardIsCompleteOnlyBetweenPlans() throws Exception {
        RecorderState recording = new RecorderState(":test", new ShardFile(directory, 7));
        recording.agentAttached();
        Files.writeString(directory.resolve("worker-7-1.json"), "of another process with the same id");
        Path file = directory.resolve("worker-7-2.json");

        recording.planStarted();
        assertEquals(false, CanonicalJson.readFile(file).get("complete"));
        recording.testStarted("a.One");
        recording.shutdown();
        assertEquals(false, CanonicalJson.readFile(file).get("complete"));
        recording.testFinished("a.One");
        recording.creationStarted("in the background");
        recording.planFinished();
        assertEquals(true, CanonicalJson.readFile(file).get("complete"));
        recording.planStarted();
        assertEquals(false, CanonicalJson.readFile(file).get("complete"));
        recording.planFinished();
        recording.shutdown();
        assertEquals(true, CanonicalJson.readFile(file).get("complete"));
        assertEquals("of another process with the same id", Files.readString(directory.resolve("worker-7-1.json")));
        assertEquals(CanonicalJson.write(CanonicalJson.readFile(file)), Files.readString(file));
        try (var files = Files.list(directory)) {
            assertEquals(2, files.count());
        }
    }

    @Test
    void anUnwritableShardDoesNotThrow() throws Exception {
        Path file = Files.writeString(directory.resolve("file"), "");
        RecorderState recording = new RecorderState(":test", new ShardFile(file, 7));
        recording.planStarted();
        assertTrue(recording.toShard(true).get("uncertain").toString().contains("could not be written"));
    }

    @Test
    void jsonEqualsTheCanonicalFormOfTheCore() {
        Object value = Map.of("b", List.of(), "a", Map.of(), "text", "\"\\\n\r\t\u0001\u007f\ud83d\u00e9/",
                "list", List.of(1, 2L, true, List.of("x")), "map", Map.of("z", false, "y", "1"));
        assertEquals(CanonicalJson.write(value), ShardJson.write(value));
    }

    private int id(String className) {
        return state.store().register(className, "digest", List.of("run()V"), false).get("run()V");
    }

    private void run(String className) {
        MethodEntry.hit(id(className));
    }

    private Map<String, Object> shard() {
        return state.toShard(true);
    }

    private Map<?, ?> boot() {
        return (Map<?, ?>) shard().get("boot");
    }

    private Map<?, ?> stats() {
        return (Map<?, ?>) shard().get("stats");
    }

    @SuppressWarnings("unchecked")
    private Set<String> uncertain() {
        return (Set<String>) shard().get("uncertain");
    }
}
