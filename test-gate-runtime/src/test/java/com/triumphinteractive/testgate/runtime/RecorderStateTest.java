package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.FutureTask;
import java.util.stream.IntStream;
import java.util.stream.Stream;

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
        recorder.contextEvicted();

        assertEquals(List.of(3, 1), List.of(stats().get("boots"), stats().get("evictions")));
        assertEquals(Set.of("boots", "evictions", "gapFlushes", "millis"), stats().keySet());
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
    void whatAKeptContainerMakesBelongsToTheBootSetAndToItsTestClass() {
        recorder.testStarted("a.One");
        run("a/Before");
        recorder.keepStarted("x");
        run("a/Made");
        recorder.keepFinished("x");
        run("a/After");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Made"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Before", "a/Made", "a/After")), shard().get("tests"));
        assertEquals(Set.of("a.One"), shard().get("contextTests"));
    }

    /** A thread in the background may make a shared context create a bean at any time. */
    @Test
    void aKeepWindowMayOverlapTestClasses() {
        recorder.testStarted("a.One");
        recorder.keepStarted("x");
        run("a/InOne");
        recorder.testFinished("a.One");
        run("a/Between");
        recorder.testStarted("a.Two");
        run("a/InTwo");
        recorder.keepFinished("x");
        run("a/After");
        recorder.testFinished("a.Two");

        assertEquals(Set.of("a/InOne", "a/Between", "a/InTwo"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/InOne", "a/Between"), "a.Two", Set.of("a/Between", "a/InTwo", "a/After")),
                shard().get("tests"));
        assertEquals(Set.of("a.One", "a.Two"), shard().get("contextTests"));
        assertEquals(Set.of(), uncertain());
    }

    /**
     * The next test class reads what the container keeps, although it opened no window itself. The container is part of
     * a context that the TestContext framework hands out, so a test class that does not ask for it does not use it.
     */
    @Test
    void aTestClassThatStartsInTheWindowOfAKeptContainerUsesIt() {
        recorder.testStarted("a.One");
        recorder.containerStarted("x", true);
        recorder.keepStarted("x");
        run("a/Made");
        recorder.testFinished("a.One");
        run("a/Between");
        recorder.testStarted("a.Two");
        run("a/Later");
        recorder.keepFinished("x");
        recorder.testFinished("a.Two");
        recorder.testStarted("a.Three");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/Asked");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.Three");

        assertEquals(Set.of("a/Made", "a/Between", "a/Later"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two"), shard().get("contextTests"));
    }

    /** A library that a test class without anything kept calls ends with that class, as far as anything tells. */
    @Test
    void aCallbackBelongsToTheBootSetIfItsTestClassUsesSomethingThatIsKept() {
        recorder.testStarted("a.Plain");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/PlainCallback");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.Plain");
        recorder.testStarted("a.WithContext");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/Callback");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        run("a/Other");
        // Only now does the test class turn out to use a context.
        recorder.contextUsed();
        recorder.testFinished("a.WithContext");

        assertEquals(Set.of("a/Callback"), boot().keySet());
        assertEquals(Map.of("a.Plain", Set.of("a/PlainCallback"), "a.WithContext", Set.of("a/Callback", "a/Other")),
                shard().get("tests"));
        assertEquals(Set.of("a.WithContext"), shard().get("contextTests"));
    }

    /** The library is not the container: it may live on when the container of the test class is gone. */
    @Test
    void aCallbackInAContainerThatEndsWithItsTestClassIsStillACallback() {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/Callback");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        run("a/Bean");
        recorder.keepFinished("x");
        recorder.containerDestroyed("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Callback"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Bean", "a/Callback")), shard().get("tests"));
    }

    /** Nothing says when the object ends or who else uses it. Only what ran in the window tells that it was used. */
    @Test
    void whatAnObjectKeepsBelongsToTheBootSetAlsoInAContainerThatEnds() {
        recorder.testStarted("a.One");
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        recorder.keepStarted(BootRecorder.KEPT);
        run("a/Chosen");
        recorder.keepFinished(BootRecorder.KEPT);
        run("a/Bean");
        recorder.keepFinished("x");
        recorder.containerDestroyed("x");
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        recorder.keepStarted(BootRecorder.KEPT);
        recorder.keepFinished(BootRecorder.KEPT);
        run("a/Used");
        recorder.testFinished("a.Two");

        assertEquals(Set.of("a/Chosen"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Bean", "a/Chosen"), "a.Two", Set.of("a/Used")), shard().get("tests"));
        assertEquals(Set.of("a.One"), shard().get("contextTests"));
    }

    /**
     * Nothing says who reads a container that no test framework hands out. So every test class may, while it lives. A
     * note names the test class that left it, because that costs the later ones their precision.
     */
    @Test
    void aTestClassThatRunsWhileAKeptContainerLivesUsesIt() {
        java.io.PrintStream before = System.err;
        java.io.ByteArrayOutputStream notes = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(notes, true));
        try {
            recorder.testStarted("a.Zero");
            recorder.containerStarted("own");
            recorder.keepStarted("own");
            recorder.keepFinished("own");
            recorder.containerDestroyed("own");
            recorder.containerStarted("shared", true);
            recorder.keepStarted("shared");
            recorder.keepFinished("shared");
            recorder.testFinished("a.Zero");
            assertEquals("", notes.toString());
            recorder.containerDestroyed("shared");

            recorder.testStarted("a.One");
            recorder.containerStarted("x");
            recorder.keepStarted("x");
            run("a/Made");
            recorder.keepFinished("x");
            recorder.testFinished("a.One");
        } finally {
            System.setErr(before);
        }
        assertTrue(notes.toString().startsWith("Test Gate: a bean factory or an application context that was made "
                + "during test class a.One was not destroyed when the class ended."), notes.toString());
        recorder.testStarted("a.Two");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/Asked");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.Two");
        recorder.containerDestroyed("x");
        recorder.testStarted("a.Three");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/Late");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.Three");

        assertEquals(Set.of("a/Made", "a/Asked"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two", "a.Zero"), shard().get("contextTests"));
        assertEquals(Set.of(), uncertain());
    }

    /**
     * A test class leaves a context without closing it. The engine still holds the test instance when it reports the
     * end of the class, and lets go of it before the next class starts. What nothing reaches then, no later test class
     * can use, so it is as good as destroyed. What ran for it stays in the coverage of the class that made it.
     */
    @Test
    void aContainerThatNothingReachesWhenTheNextTestClassStartsBelongsToItsTestClass() {
        String notes = notesOf(() -> withWindows(() -> {
            recorder.testStarted("a.One");
            leave(held = new Object(), "a/Made");
            callback("a/Asked");
            recorder.testFinished("a.One");
            run("a/Between");
            held = null;
            recorder.testStarted("a.Two");
            callback("a/Later");
            recorder.testFinished("a.Two");
        }));

        assertEquals(Map.of(), boot());
        assertEquals(Map.of("a.One", Set.of("a/Made", "a/Asked", "a/Between"), "a.Two",
                Set.of("a/Between", "a/Later")), shard().get("tests"));
        assertEquals(Set.of(), shard().get("contextTests"));
        assertEquals(Set.of(), uncertain());
        assertEquals("", notes);
    }

    /** Whoever still reaches it may hand it to a later test class. Once it is gone, the classes after that are free. */
    @Test
    void aContainerThatIsStillReachedWhenTheNextTestClassStartsIsKept() {
        String notes = notesOf(() -> withWindows(() -> {
            recorder.testStarted("a.One");
            leave(held = new StringBuilder(), "a/Made");
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            callback("a/Asked");
            leave(new Object(), "a/Own");
            recorder.testFinished("a.Two");
            recorder.testStarted("a.Three");
            callback("a/AlsoAsked");
            leave(new Object(), "a/Own");
            recorder.testFinished("a.Three");
            held = null;
            recorder.testStarted("a.Four");
            callback("a/Free");
            recorder.testFinished("a.Four");
        }));

        assertEquals(Set.of("a/Made", "a/Asked", "a/AlsoAsked"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two", "a.Three"), shard().get("contextTests"));
        assertEquals(Map.of("a.One", Set.of("a/Made"), "a.Two", Set.of("a/Asked", "a/Own"), "a.Three",
                Set.of("a/AlsoAsked", "a/Own"), "a.Four", Set.of("a/Free")), shard().get("tests"));
        assertTrue(notes.startsWith("Test Gate: a bean factory or an application context that was made during test "
                + "class a.One was not destroyed when the class ended."), notes);
        assertTrue(notes.contains("java.lang.StringBuilder"), notes);
        assertEquals(1, notes.lines().count(), notes);
    }

    /** A bean in a static field outlives the context that made it, and a later test class gets it without making it. */
    @Test
    void aContainerIsKeptWhileSomethingReachesWhatItMade() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            leave(new Object(), "a/Made", held = new StringBuilder());
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            callback("a/Asked");
            leave(new Object(), "a/Own", "a constant is always reached, and leads to nothing");
            recorder.testFinished("a.Two");
            held = null;
            recorder.testStarted("a.Three");
            callback("a/Free");
            recorder.testFinished("a.Three");
        });

        assertEquals(Set.of("a/Made", "a/Asked"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two"), shard().get("contextTests"));
    }

    /**
     * A context and its bean factory are two containers. The refresh configures a bean that the bean factory made, or
     * changes the definition of one that it makes later. Whoever has the bean has what the refresh did to it.
     */
    @Test
    void aContextIsKeptWhileSomethingReachesABeanOfItsBeanFactory() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            leaveContext(new Object(), new Object(), held = new StringBuilder(), null);
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            leaveContext(new Object(), new Object(), new StringBuilder(), held = new StringBuilder());
            recorder.testFinished("a.Two");
            recorder.testStarted("a.Three");
            recorder.testFinished("a.Three");
        });

        assertEquals(Set.of("a/Created", "a/Refresh", "a/Lazy"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two", "a.Three"), shard().get("contextTests"));
    }

    /** With nothing left of either of them, both are gone. */
    @Test
    void aContextAndItsBeanFactoryAreGoneTogether() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            leaveContext(new Object(), new Object(), new StringBuilder(), new StringBuilder());
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            recorder.testFinished("a.Two");
        });

        assertEquals(Map.of(), boot());
        assertEquals(Map.of("a.One", Set.of("a/Created", "a/Refresh", "a/Lazy"), "a.Two", Set.of()),
                shard().get("tests"));
        assertEquals(Set.of(), shard().get("contextTests"));
    }

    /** What a Spring Boot application does after the refresh of its context, such as a runner, is in its own window. */
    @Test
    void anApplicationIsKeptWhileSomethingReachesABeanOfItsContext() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            runApplication(new Object(), new Object(), new Object(), held = new StringBuilder());
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            recorder.testFinished("a.Two");
        });

        assertEquals(Set.of("a/Created", "a/Refresh", "a/Runner"), boot().keySet());
    }

    /** Whichever container is decided first: a bean of one stays in sight when the other one is settled. */
    @Test
    void theDecisionAboutOneContainerForgetsNothingOfAnother() {
        for (boolean outer : new boolean[] {true, false}) {
            RecorderState recording = new RecorderState(":test", null);
            TestGateRecorder calls = new TestGateRecorder(recording);
            ContextLoads before = ContextLoads.current;
            ContextLoads.current = new ContextLoads(calls);
            try {
                calls.testStarted("a.One");
                Object[] context = {new Object()};
                Object[] bean = {new StringBuilder()};
                nested(recording, outer ? context[0] : new Object(), outer ? new Object() : context[0], bean[0]);
                calls.testFinished("a.One");
                calls.testStarted("a.Two");
                leaveIn(recording, new Object());
                calls.testFinished("a.Two");
                context[0] = null;
                calls.testStarted("a.Three");
                calls.testFinished("a.Three");
                assertTrue(((Set<?>) recording.toShard(true).get("contextTests")).contains("a.Three"),
                        outer + " " + bean[0].getClass());
            } finally {
                ContextLoads.current = before;
            }
        }
    }

    private static void nested(RecorderState recording, Object outer, Object inner, Object bean) {
        ContextLoads.keepStarted(outer, "REFRESH a.Context.refresh");
        ContextLoads.singletonStarted(inner, "bean", "SINGLETON a.Factory.getSingleton");
        run(recording, "a/Created");
        ContextLoads.keepFinished(bean, "SINGLETON a.Factory.getSingleton");
        ContextLoads.keepFinished("REFRESH a.Context.refresh");
    }

    private static void leaveIn(RecorderState recording, Object container) {
        ContextLoads.keepStarted(container, "REFRESH a.Context.refresh");
        run(recording, "a/Own");
        ContextLoads.keepFinished("REFRESH a.Context.refresh");
    }

    /**
     * Spock runs the initializers of shared fields before the class starts, as a start and an end of their own. The
     * test instance has what they made, and the class closes it.
     */
    @Test
    void whatASharedInitializerMadeIsDecidedAfterItsOwnTestClass() {
        String notes = notesOf(() -> withWindows(() -> {
            String owner = recorder.initializerStarted("a.One");
            leave(held = new Object(), "a/Made");
            recorder.testFinished(owner);
            recorder.testStarted("a.One");
            callback("a/Asked");
            ContextLoads.destroyed(held, "DESTROY a.Context.destroyBeans");
            recorder.testFinished("a.One");
            owner = recorder.initializerStarted("a.Two");
            leave(held = new Object(), "a/Made");
            recorder.testFinished(owner);
            recorder.testStarted("a.Two");
            recorder.testFinished("a.Two");
            recorder.testStarted("a.Three");
            recorder.testFinished("a.Three");
        }));

        assertEquals(Set.of("a/Made"), boot().keySet());
        assertEquals(Set.of("a.Two", "a.Three"), shard().get("contextTests"));
        assertTrue(notes.contains("during test class a.Two was not destroyed"), notes);
        assertEquals(1, notes.lines().count(), notes);
    }

    /** With {@code -XX:+DisableExplicitGC}, nobody knows what is reached. The note must not say that something is. */
    @Test
    void aJvmThatDoesNotCollectOnRequestKeepsEverything() {
        state.collector = () -> { };
        String notes = notesOf(() -> withWindows(() -> {
            recorder.testStarted("a.One");
            leave(new Object(), "a/Made");
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            recorder.testFinished("a.Two");
        }));

        assertEquals(Set.of("a/Made"), boot().keySet());
        assertTrue(notes.contains("did not collect its garbage"), notes);
        assertFalse(notes.contains("Something still reaches"), notes);
    }

    /** Few collections are not worth a word. */
    @Test
    void theEndOfTheTestPlanNamesTheCostOfManyCollections() {
        for (int left : new int[] {10, 11}) {
            RecorderState recording = new RecorderState(":test", new ShardFile(directory, left));
            recording.agentAttached();
            TestGateRecorder calls = new TestGateRecorder(recording);
            ContextLoads before = ContextLoads.current;
            ContextLoads.current = new ContextLoads(calls);
            try {
                String notes = notesOf(() -> {
                    recording.planStarted();
                    for (int i = 0; i < left; i++) {
                        calls.testStarted("a.Test" + i);
                        leaveIn(recording, new Object());
                        calls.testFinished("a.Test" + i);
                    }
                    recording.planFinished();
                });
                assertTrue(left == 10 ? notes.isEmpty()
                        : notes.startsWith("Test Gate: in this JVM of :test, 11 garbage collections in "), notes);
            } finally {
                ContextLoads.current = before;
            }
        }
    }

    /** As Spring does it: the bean factory makes a bean in the refresh, and perhaps one more afterwards. */
    private void leaveContext(Object context, Object factory, Object bean, Object later) {
        ContextLoads.keepStarted(context, "REFRESH a.Context.refresh");
        ContextLoads.singletonStarted(factory, "bean", "SINGLETON a.Factory.getSingleton");
        run("a/Created");
        ContextLoads.keepFinished(bean, "SINGLETON a.Factory.getSingleton");
        run("a/Refresh");
        ContextLoads.keepFinished("REFRESH a.Context.refresh");
        if (later != null) {
            ContextLoads.singletonStarted(factory, "later", "SINGLETON a.Factory.getSingleton");
            run("a/Lazy");
            ContextLoads.keepFinished(later, "SINGLETON a.Factory.getSingleton");
        }
    }

    private void runApplication(Object application, Object context, Object factory, Object bean) {
        ContextLoads.keepStarted(application, "RUN a.Application.run");
        leaveContext(context, factory, bean, null);
        run("a/Runner");
        ContextLoads.runFinished(context, "RUN a.Application.run");
    }

    /**
     * A library reads its own data with a bean factory and keeps the data. No code of the project ran for it, so nobody
     * can miss such code. The bean factory itself still counts: it can make more.
     */
    @Test
    void whatAContainerMadeWithoutCodeOfTheProjectDoesNotKeepIt() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            ContextLoads.keepStarted(new Object(), "REFRESH a.Context.refresh");
            ContextLoads.keepFinished(held = new StringBuilder(), "REFRESH a.Context.refresh");
            run("a/Test");
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            callback("a/Free");
            recorder.testFinished("a.Two");
            recorder.testStarted("a.Three");
            ContextLoads.keepStarted(held = new Object(), "REFRESH a.Context.refresh");
            ContextLoads.keepFinished("REFRESH a.Context.refresh");
            recorder.testFinished("a.Three");
            recorder.testStarted("a.Four");
            callback("a/Asked");
            recorder.testFinished("a.Four");
        });

        assertEquals(Set.of("a/Asked"), boot().keySet());
        assertEquals(Set.of("a.Three", "a.Four"), shard().get("contextTests"));
    }

    /** No test class follows the last one, so the end of the test plan decides. Until then nobody knows. */
    @Test
    void theEndOfTheTestPlanDecidesAboutWhatTheLastTestClassLeft() {
        state.agentAttached();
        withWindows(() -> {
            state.planStarted();
            recorder.testStarted("a.One");
            leave(held = new Object(), "a/Made");
            recorder.testFinished("a.One");
            assertEquals(Set.of("a/Made"), boot().keySet());
            assertEquals(Set.of("a.One"), shard().get("contextTests"));
            held = null;
            state.planFinished();
        });

        assertEquals(Map.of(), boot());
        assertEquals(Map.of("a.One", Set.of("a/Made")), shard().get("tests"));
        assertEquals(Set.of(), shard().get("contextTests"));
    }

    /** The value of a future is still made for it, so somebody has something of the container that is gone. */
    @Test
    void aWindowThatIsStillOpenKeepsAContainerThatNothingReaches() {
        java.util.concurrent.CompletableFuture<Object> pending = new java.util.concurrent.CompletableFuture<>();
        withWindows(() -> {
            recorder.testStarted("a.One");
            leave(new Object(), "a/Made", pending);
            recorder.testFinished("a.One");
            recorder.testStarted("a.Two");
            run("a/Completing");
            pending.complete("done");
            recorder.testFinished("a.Two");
        });

        assertEquals(Set.of("a/Made", "a/Completing"), boot().keySet());
        assertEquals(Set.of("a.One", "a.Two"), shard().get("contextTests"));
    }

    /** What is made between two test classes may be for the later one, so the start of that one decides nothing. */
    @Test
    void aContainerThatIsMadeBetweenTwoTestClassesIsDecidedAfterTheLaterOne() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            recorder.testFinished("a.One");
            leave(held = new Object(), "a/Made");
            recorder.testStarted("a.Two");
            ContextLoads.destroyed(held, "DESTROY a.Context.destroyBeans");
            recorder.testFinished("a.Two");
        });

        assertEquals(Map.of(), boot());
        assertEquals(Map.of("a.One", Set.of("a/Made"), "a.Two", Set.of("a/Made")), shard().get("tests"));
    }

    /** One line at the end says what put classes into the boot set. Without a boot set there is no line. */
    @Test
    void theEndOfTheTestPlanNamesWhatPutClassesIntoTheBootSet() {
        RecorderState recording = new RecorderState(":test", new ShardFile(directory, 7));
        recording.agentAttached();
        TestGateRecorder calls = new TestGateRecorder(recording);
        ContextLoads before = ContextLoads.current;
        ContextLoads.current = new ContextLoads(calls);
        try {
            assertEquals("", notesOf(() -> {
                recording.planStarted();
                calls.testStarted("a.Zero");
                run(recording, "a/Free");
                calls.testFinished("a.Zero");
                recording.planFinished();
            }));
            String notes = notesOf(() -> {
                recording.planStarted();
                calls.testStarted("a.One");
                ContextLoads.keepStarted(held = new StringBuilder(), "REFRESH a.Context.refresh");
                run(recording, "a/Made");
                ContextLoads.keepFinished("REFRESH a.Context.refresh");
                calls.testFinished("a.One");
                for (String test : List.of("a.Two", "a.Three")) {
                    calls.testStarted(test);
                    ContextLoads.callbackStarted();
                    run(recording, "a/Asked");
                    run(recording, test.replace('.', '/'));
                    ContextLoads.callbackFinished();
                    calls.testFinished(test);
                }
                recording.planFinished();
            });

            String origin = "the java.lang.StringBuilder made during test class a.One";
            assertEquals("Test Gate: the boot set of this JVM of :test has methods of 4 class(es), and an edit of one of "
                    + "them runs all tests of the task: 3 by callbacks in test classes that use something that is kept; 1 by "
                    + origin + "; 2 test class(es) count as users of something that is kept because they started after "
                    + origin + " was left", notes.lines().toList().getLast());
            assertEquals(2, notes.lines().count(), notes);
        } finally {
            ContextLoads.current = before;
        }
    }

    private static void run(RecorderState recording, String className) {
        MethodEntry.hit(recording.store().register(className, "digest", List.of("run()V"), false).get("run()V"));
    }

    /** Stands for the test instance, or for a static field. */
    private Object held;

    /** The object is a parameter only, so that no variable of a test reaches it. */
    private void leave(Object container, String made) {
        leave(container, made, null);
    }

    private void leave(Object container, String made, Object result) {
        ContextLoads.keepStarted(container, "REFRESH a.Context.refresh");
        run(made);
        ContextLoads.keepFinished(result, "REFRESH a.Context.refresh");
    }

    private void callback(String called) {
        ContextLoads.callbackStarted();
        run(called);
        ContextLoads.callbackFinished();
    }

    private static String notesOf(Runnable work) {
        java.io.PrintStream before = System.err;
        java.io.ByteArrayOutputStream notes = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(notes, true));
        try {
            work.run();
        } finally {
            System.setErr(before);
        }
        return notes.toString();
    }

    @Test
    void aBootDuringAKeepWindowBelongsToTheBootSetOnly() {
        recorder.testStarted("a.One");
        recorder.keepStarted("x");
        recorder.bootStarted("y");
        run("a/Boot");
        recorder.bootFinished("y");
        recorder.keepFinished("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Boot"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of()), shard().get("tests"));
    }

    /** The window began in the boot of another context, on another thread, and that boot is over. */
    @Test
    void aKeepWindowThatOutlivesABootGoesOn() {
        recorder.testStarted("a.One");
        recorder.bootStarted("y");
        recorder.keepStarted("x");
        recorder.bootFinished("y");
        run("a/Made");
        recorder.keepFinished("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Made"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made")), shard().get("tests"));
    }

    @Test
    void aContainerThatIsDestroyedInItsTestClassBelongsToThatClass() {
        recorder.testStarted("a.One");
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        run("a/Made");
        recorder.keepFinished("x");
        // Until then, nobody knows.
        assertEquals(Set.of("a/Made"), boot().keySet());
        assertEquals(Set.of("a.One"), shard().get("contextTests"));
        recorder.containerDestroyed("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of(), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made")), shard().get("tests"));
        assertEquals(Set.of(), shard().get("contextTests"));
    }

    @Test
    void aContainerThatOutlivesItsTestClassBelongsToTheBootSet() {
        recorder.testStarted("a.One");
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        run("a/Made");
        recorder.keepFinished("x");
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        recorder.containerDestroyed("x");
        recorder.keepStarted("x");
        run("a/Later");
        recorder.keepFinished("x");
        recorder.testFinished("a.Two");

        assertEquals(Set.of("a/Made", "a/Later"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made"), "a.Two", Set.of("a/Later")), shard().get("tests"));
        assertEquals(Set.of("a.One", "a.Two"), shard().get("contextTests"));
    }

    /** A context that closes while one of its beans is still created: what follows cannot be told apart, so it is kept. */
    @Test
    void whatFollowsTheEndOfAContainerInItsOwnWindowBelongsToTheBootSet() {
        recorder.testStarted("a.One");
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        run("a/Before");
        recorder.containerDestroyed("x");
        run("a/After");
        recorder.keepFinished("x");
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/After"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Before", "a/After")), shard().get("tests"));
    }

    /** One window in another: the hits belong to the boot set if one of the two containers is kept. */
    @Test
    void containersInEachOtherAreDecidedTogether() {
        recorder.testStarted("a.One");
        for (String kept : List.of("outer", "inner", "none")) {
            recorder.containerStarted("outer");
            recorder.containerStarted("inner");
            recorder.keepStarted("outer");
            run("a/Outer" + kept);
            recorder.keepStarted("inner");
            run("a/Both" + kept);
            recorder.keepFinished("inner");
            recorder.keepFinished("outer");
            List.of("outer", "inner").stream().filter(name -> !name.equals(kept)).forEach(recorder::containerDestroyed);
            recorder.testFinished("a.One");
            recorder.testStarted("a.One");
            recorder.containerDestroyed(kept);
        }
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Outerouter", "a/Bothouter", "a/Bothinner"), boot().keySet());
        assertEquals(Set.of("a/Outerouter", "a/Bothouter", "a/Outerinner", "a/Bothinner", "a/Outernone", "a/Bothnone"),
                ((Map<?, ?>) shard().get("tests")).get("a.One"));
    }

    /** A Spring Boot application has no end of its own. What it ran before and after the refresh ends with its context. */
    @Test
    void aContainerThatFollowsAnotherOneSharesItsFate() {
        for (String fate : List.of("Destroyed", "Kept", "Failed")) {
            recorder.testStarted("a.One");
            recorder.containerStarted("application");
            recorder.keepStarted("application");
            run("a/Before" + fate);
            recorder.containerStarted("context");
            recorder.keepStarted("context");
            run("a/Refresh" + fate);
            recorder.keepFinished("context");
            run("a/After" + fate);
            recorder.containerFollows("application", fate.equals("Failed") ? null : "context");
            recorder.keepFinished("application");
            run("a/Test" + fate);
            if (!fate.equals("Kept")) {
                recorder.containerDestroyed("context");
            }
            recorder.testFinished("a.One");
            recorder.containerDestroyed("context");
        }

        assertEquals(Set.of("a/BeforeKept", "a/RefreshKept", "a/AfterKept", "a/BeforeFailed", "a/RefreshFailed",
                "a/AfterFailed"), boot().keySet());
        assertTrue(state.segments() < 14, "segments: " + state.segments());
    }

    @Test
    void aContainerBetweenTestClassesBelongsToBothNeighborsUntilItIsDestroyed() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        recorder.containerStarted("x");
        recorder.keepStarted("x");
        run("a/Made");
        recorder.keepFinished("x");
        recorder.testStarted("a.Two");
        recorder.containerDestroyed("x");
        recorder.testFinished("a.Two");

        assertEquals(Set.of(), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made"), "a.Two", Set.of("a/Made")), shard().get("tests"));
        assertEquals(Set.of(), shard().get("contextTests"));
    }

    /** Otherwise a test that asks a context in a loop for something that it does not keep would fill the memory. */
    @Test
    void manyWindowsNeedFewSegments() {
        recorder.testStarted("a.One");
        for (int i = 0; i < 1000; i++) {
            recorder.keepStarted("x");
            run("a/Made");
            recorder.keepFinished("x");
            run("a/Test");
            recorder.bootStarted("y");
            run("a/Boot");
            recorder.bootFinished("y");
        }
        recorder.testFinished("a.One");
        for (int i = 0; i < 1000; i++) {
            recorder.keepStarted("x");
            run("a/Between");
            recorder.keepFinished("x");
        }
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");

        assertTrue(state.segments() < 14, "segments: " + state.segments());
        assertEquals(Set.of("a/Made", "a/Boot", "a/Between"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Made", "a/Test", "a/Between"), "a.Two", Set.of("a/Between")),
                shard().get("tests"));
    }

    /** A test class may start a context of its own for each of its methods, or many more. */
    @Test
    void manyContainersNeedFewSegments() {
        recorder.testStarted("a.One");
        for (int i = 0; i < 1000; i++) {
            recorder.containerStarted("own-" + i);
            recorder.containerStarted("left-" + i);
            recorder.keepStarted("own-" + i);
            run("a/Own");
            recorder.keepFinished("own-" + i);
            recorder.keepStarted("left-" + i);
            run("a/Left");
            recorder.keepFinished("left-" + i);
            recorder.containerDestroyed("own-" + i);
        }
        recorder.testFinished("a.One");

        assertTrue(state.segments() < 14, "segments: " + state.segments());
        assertEquals(Set.of("a/Left"), boot().keySet());
        assertEquals(Map.of("a.One", Set.of("a/Own", "a/Left")), shard().get("tests"));
    }

    /** The methods of a large project need an array of some size, and a context may make something for every request. */
    @Test
    void windowsCostNoMemory() {
        state.store().register("a/Large", "digest", IntStream.range(0, 20_000).mapToObj(i -> "m" + i + "()V").toList(), false);
        recorder.testStarted("a.One");
        recorder.bootStarted("x");
        recorder.bootFinished("x");
        var thread = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = thread.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 1000; i++) {
            recorder.bootStarted("x");
            recorder.bootFinished("x");
        }
        long allocated = thread.getCurrentThreadAllocatedBytes() - before;

        assertTrue(allocated < 2_000_000, "bytes: " + allocated);
    }

    /** A library may call a callback for every row of a result, and one callback may call another. */
    @Test
    void aCallbackWindowAllocatesNothing() {
        assertEquals(0, id("a/Called"));
        ContextLoads before = ContextLoads.current;
        ContextLoads.current = new ContextLoads(recorder);
        try {
            recorder.testStarted("a.One");
            recorder.contextUsed();
            long bytes = 0;
            for (int round = 0; round < 3; round++) {
                bytes = allocatedBy(() -> {
                    for (int i = 0; i < 100_000; i++) {
                        ContextLoads.callbackStarted();
                        MethodEntry.hit(0);
                        ContextLoads.callbackStarted();
                        ContextLoads.callbackReturned("value", "a.Called.inner");
                        ContextLoads.keptStarted("ROW a.Library.keep");
                        ContextLoads.keepFinished("value", "ROW a.Library.keep");
                        ContextLoads.callbackFinished();
                    }
                });
            }
            recorder.testFinished("a.One");

            assertTrue(bytes < 100_000, "bytes for 100,000 windows: " + bytes);
            assertEquals(Set.of("a/Called"), boot().keySet());
            assertEquals(Set.of(), uncertain());
        } finally {
            ContextLoads.current = before;
        }
    }

    /**
     * The same outside of a test class: before the first one, while a context boots, and between two test classes.
     * What such a window means for the test classes after it is decided when the next one starts, and not at each
     * window.
     */
    @Test
    void aCallbackWindowOutsideOfATestClassAllocatesNothing() {
        assertEquals(0, id("a/Called"));
        withWindows(() -> {
            Map<String, Long> bytes = new java.util.TreeMap<>();
            bytes.put("before the first test class", allocatedByWindows());
            recorder.testStarted("a.One");
            recorder.contextUsed();
            recorder.bootStarted("load-1");
            bytes.put("while a context boots", allocatedByWindows());
            recorder.bootFinished("load-1");
            recorder.testFinished("a.One");
            bytes.put("between two test classes", allocatedByWindows());
            recorder.testStarted("a.Two");
            recorder.testFinished("a.Two");

            bytes.forEach((where, allocated) -> assertTrue(allocated < 100_000,
                    "bytes for 100,000 windows " + where + ": " + bytes));
            assertEquals(Set.of("a/Called"), boot().keySet());
            assertEquals(Map.of("a.One", Set.of("a/Called"), "a.Two", Set.of("a/Called")), shard().get("tests"));
            assertEquals(Set.of(), uncertain());
        });
    }

    private long allocatedByWindows() {
        long bytes = 0;
        for (int round = 0; round < 3; round++) {
            bytes = allocatedBy(() -> {
                for (int i = 0; i < 100_000; i++) {
                    ContextLoads.callbackStarted();
                    MethodEntry.hit(0);
                    ContextLoads.callbackReturned("value", "a.Called.run");
                }
            });
        }
        return bytes;
    }

    /** Spock runs the initializers of shared fields before the platform reports the start of the specification. */
    @Test
    void anInitializerBelongsToTheRunningSuiteOrToItsClass() {
        recorder.suiteStarted("a.Suite");
        assertEquals("a.Suite", recorder.initializerStarted("a.Spec"));
        run("a/InSuite");
        recorder.testFinished("a.Suite");
        // The suite is still running.
        run("a/AfterTheInitializer");
        recorder.testFinished("a.Suite");
        assertEquals("a.Spec", recorder.initializerStarted("a.Spec"));
        run("a/InSpec");
        recorder.testFinished("a.Spec");

        assertEquals(Map.of("a.Suite", Set.of("a/InSuite", "a/AfterTheInitializer"), "a.Spec", Set.of("a/InSpec")),
                shard().get("tests"));
        assertEquals(Set.of(), uncertain());
        assertEquals(Set.of(), boot().keySet());
    }

    /** Another test class that runs is no suite, and a class that starts beside a suite is no member. */
    @Test
    void anInitializerDoesNotHideAnOverlap() {
        recorder.testStarted("a.Other");
        assertEquals("a.Spec", recorder.initializerStarted("a.Spec"));
        recorder.testFinished("a.Spec");
        recorder.testFinished("a.Other");
        assertEquals(Set.of("Test classes overlapped: a.Other, a.Spec"), uncertain());

        recorder.suiteStarted("a.Suite");
        recorder.testStarted("a.Beside");
        recorder.testFinished("a.Beside");
        recorder.testFinished("a.Suite");
        assertTrue(uncertain().contains("Test classes overlapped: a.Beside, a.Suite"), uncertain().toString());
    }

    /** A stream of a build may block, or call code that needs the recorder. The note is written without the lock. */
    @Test
    void theNoteAboutAContainerThatIsLeftIsWrittenWithoutTheLockOfTheRecorder() {
        assertEquals(List.of(false), lockedWhilePrinting(state, () -> {
            recorder.testStarted("a.One");
            recorder.containerStarted("x");
            recorder.keepStarted("x");
            recorder.keepFinished("x");
            recorder.testFinished("a.One");
        }));
    }

    @Test
    void theNoteAboutAShardThatCannotBeWrittenIsWrittenWithoutTheLockOfTheRecorder() throws Exception {
        Path file = Files.writeString(directory.resolve("file"), "");
        RecorderState recording = new RecorderState(":test", new ShardFile(file, 7));

        assertEquals(List.of(false, false, false), lockedWhilePrinting(recording, () -> {
            recording.planStarted();
            recording.testStarted("a.One");
            recording.planFinished();
            recording.shutdown();
        }));
    }

    /** For each line on the standard error stream, whether the thread had the lock. */
    private static List<Boolean> lockedWhilePrinting(RecorderState recording, Runnable work) {
        List<Boolean> locked = new java.util.ArrayList<>();
        java.io.PrintStream before = System.err;
        System.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()) {
            @Override
            public void println(String line) {
                locked.add(Thread.holdsLock(recording));
            }
        });
        try {
            work.run();
        } finally {
            System.setErr(before);
        }
        return locked;
    }

    /** The value of a future is made after the callback has returned, by whoever completes it. */
    @Test
    void aFutureThatAWindowReturnsKeepsTheWindowOpenUntilItIsComplete() {
        withWindows(() -> {
            recorder.testStarted("a.One");
            recorder.contextUsed();
            CompletableFuture<String> ofCallback = new CompletableFuture<>();
            CompletableFuture<String> ofObject = new CompletableFuture<>();
            ContextLoads.callbackStarted();
            run("a/Callback");
            ContextLoads.callbackReturned(ofCallback, "a.Callback.load");
            run("a/CompletesCallback");
            ofCallback.complete("value");
            run("a/Between");
            ContextLoads.keptStarted("ROW a.Library.keep");
            ContextLoads.keepFinished(ofObject, "ROW a.Library.keep");
            run("a/CompletesObject");
            ofObject.completeExceptionally(new IllegalStateException());
            run("a/After");
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned(CompletableFuture.completedFuture("value"), "a.Callback.load");
            run("a/AfterComplete");
            recorder.testFinished("a.One");

            assertEquals(Set.of("a/Callback", "a/CompletesCallback", "a/CompletesObject"), boot().keySet());
            assertEquals(Set.of(), uncertain());
        });
    }

    /** A future returned by a callback of a context user still belongs to the boot set if it completes in a plain test. */
    @Test
    void aFutureReturnedByACallbackBelongsToTheBootSetEvenDuringAPlainTest() {
        withWindows(() -> {
            CompletableFuture<String> future = new CompletableFuture<>();
            recorder.testStarted("a.First");
            recorder.contextUsed();
            ContextLoads.callbackStarted();
            run("a/Callback");
            ContextLoads.callbackReturned(future, "a.Callback.load");
            recorder.testFinished("a.First");

            recorder.testStarted("a.Plain");
            run("a/CompletesDuringPlain");
            future.complete("value");
            run("a/AfterComplete");
            recorder.testFinished("a.Plain");

            recorder.testStarted("a.Second");
            recorder.contextUsed();
            recorder.testFinished("a.Second");

            assertEquals(Set.of("a/Callback", "a/CompletesDuringPlain"), boot().keySet());
            assertEquals(Set.of(), uncertain());
        });
    }

    /**
     * A boot, and the restart of a context, may use a container of their own that ends with them or with the test
     * class. What it made is for the context, so the container does not decide about the future that it returned.
     */
    @Test
    void whatCompletesAFutureOfATemporaryContainerOfABootBelongsToTheBootSet() {
        withWindows(() -> {
            Object delegate = fakeDelegate();
            Object context = new Object();
            Object inBoot = new Object();
            CompletableFuture<String> ofBoot = new CompletableFuture<>();
            recorder.testStarted("a.Boots");
            ContextLoads.loadStarted(delegate, new Object(), false, "LOAD a.Delegate.loadContext");
            ContextLoads.singletonStarted(inBoot, "temporary", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(ofBoot, "SINGLETON a.BF.getSingleton");
            ContextLoads.loadFinished(context, "LOAD a.Delegate.loadContext");
            run("a/AfterTheBoot");
            ContextLoads.destroyed(inBoot, "DESTROY a.BF.destroySingletons");
            run("a/AfterTheContainer");
            ofBoot.complete("value");
            run("a/AfterTheFuture");
            recorder.testFinished("a.Boots");

            Object inRestart = new Object();
            CompletableFuture<String> ofRestart = new CompletableFuture<>();
            recorder.testStarted("a.Restarts");
            ContextLoads.loadStarted(delegate, new Object(), true, "LOAD a.Delegate.loadContext");
            ContextLoads.cacheAnswered(context);
            ContextLoads.switchStarted("SWITCH a.Context.restart");
            ContextLoads.singletonStarted(inRestart, "temporary", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(ofRestart, "SINGLETON a.BF.getSingleton");
            ContextLoads.switchFinished("SWITCH a.Context.restart");
            ContextLoads.loadFinished(context, "LOAD a.Delegate.loadContext");
            run("a/AfterTheRestart");
            ContextLoads.destroyed(inRestart, "DESTROY a.BF.destroySingletons");
            ofRestart.complete("value");
            recorder.testFinished("a.Restarts");

            assertEquals(Set.of("a/AfterTheBoot", "a/AfterTheContainer", "a/AfterTheRestart"), boot().keySet());
            assertEquals(Set.of(), uncertain());
        });
    }

    /**
     * A returned future and an unfollowable asynchronous result follow every enclosing window: a boot stands for all,
     * and nested containers with different fates each count on their own.
     */
    @Test
    void aFutureFollowsEveryEnclosingWindow() {
        FutureTask<String> pending = new FutureTask<>(() -> "value");
        withWindows(() -> {
            // Callback inside a boot window: completing later during a plain test still belongs to the boot set.
            CompletableFuture<String> inBoot = new CompletableFuture<>();
            recorder.testStarted("a.BootUser");
            recorder.contextUsed();
            Object delegate = fakeDelegate();
            ContextLoads.loadStarted(delegate, new Object(), false, "LOAD a.Delegate.loadContext");
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned(inBoot, "a.Loader.asyncLoad");
            ContextLoads.loadFinished(null, "LOAD a.Delegate.loadContext");
            recorder.testFinished("a.BootUser");

            recorder.testStarted("a.PlainBetween");
            run("a/CompletesBootFuture");
            inBoot.complete("boot");
            run("a/PlainAfterBootFuture");
            recorder.testFinished("a.PlainBetween");

            // Nested containers: outer kept and inner destroyed -> kept (both future and unfollowable result).
            Object outerKept = new Object();
            Object innerGone = new Object();
            CompletableFuture<String> outerWins = new CompletableFuture<>();
            recorder.testStarted("a.NestedOuterKept");
            ContextLoads.singletonStarted(outerKept, "outer", "SINGLETON a.BF.getSingleton");
            ContextLoads.singletonStarted(innerGone, "inner", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(outerWins, "SINGLETON a.BF.getSingleton");
            ContextLoads.singletonStarted(innerGone, "innerPending", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(pending, "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished("outerVal", "SINGLETON a.BF.getSingleton");
            run("a/OuterKeptFuture");
            outerWins.complete("ok");
            ContextLoads.destroyed(innerGone, "DESTROY a.BF.destroySingletons");
            recorder.testFinished("a.NestedOuterKept");
            ContextLoads.destroyed(outerKept, "DESTROY a.BF.destroySingletons");

            // Nested containers: outer destroyed and inner kept -> kept.
            Object outerGone = new Object();
            Object innerKept = new Object();
            CompletableFuture<String> innerWins = new CompletableFuture<>();
            recorder.testStarted("a.NestedInnerKept");
            ContextLoads.singletonStarted(outerGone, "outer", "SINGLETON a.BF.getSingleton");
            ContextLoads.singletonStarted(innerKept, "inner", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(innerWins, "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished("outerVal", "SINGLETON a.BF.getSingleton");
            run("a/InnerKeptFuture");
            innerWins.complete("ok");
            ContextLoads.destroyed(outerGone, "DESTROY a.BF.destroySingletons");
            recorder.testFinished("a.NestedInnerKept");
            ContextLoads.destroyed(innerKept, "DESTROY a.BF.destroySingletons");

            // Nested containers: both destroyed in the same plain test -> stays scoped, doubt ignored.
            Object bothGoneOuter = new Object();
            Object bothGoneInner = new Object();
            CompletableFuture<String> bothGoneFuture = new CompletableFuture<>();
            recorder.testStarted("a.BothDestroyed");
            ContextLoads.singletonStarted(bothGoneOuter, "outer", "SINGLETON a.BF.getSingleton");
            ContextLoads.singletonStarted(bothGoneInner, "inner", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(bothGoneFuture, "SINGLETON a.BF.getSingleton");
            ContextLoads.singletonStarted(bothGoneInner, "innerAsync", "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished(pending, "SINGLETON a.BF.getSingleton");
            ContextLoads.keepFinished("outerVal", "SINGLETON a.BF.getSingleton");
            run("a/BothGoneFuture");
            bothGoneFuture.complete("ok");
            ContextLoads.destroyed(bothGoneInner, "DESTROY a.BF.destroySingletons");
            ContextLoads.destroyed(bothGoneOuter, "DESTROY a.BF.destroySingletons");
            recorder.testFinished("a.BothDestroyed");

            assertEquals(Set.of("a/CompletesBootFuture", "a/OuterKeptFuture", "a/InnerKeptFuture"), boot().keySet());
            assertEquals(1, uncertain().size(), uncertain().toString());
            assertTrue(uncertain().iterator().next().contains("for the bean innerPending,"), uncertain().toString());
        });
    }

    /** A callback still running when its test ends, or started in a boot or gap, keeps its attribution until it ends. */
    @Test
    void aCallbackThatOutlivesItsTestClassKeepsItsOpeners() {
        // Started before the first test class: belongs to the boot set even after a plain test starts.
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.testStarted("a.FirstPlain");
        run("a/BeforeFirstCompletesInPlain");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        run("a/PlainOwn");
        recorder.testFinished("a.FirstPlain");

        // Opened by a context user, still open during a later plain test and when a second callback overlaps.
        recorder.testStarted("a.ContextUser");
        recorder.contextUsed();
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.testFinished("a.ContextUser");

        recorder.testStarted("a.PlainMiddle");
        run("a/CarriedInPlain");
        recorder.uncertainIfKept("doubt in carried callback");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.PlainMiddle");

        recorder.testStarted("a.PlainAfter");
        run("a/StillCarried");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        run("a/AfterCarriedClosed");
        recorder.testFinished("a.PlainAfter");

        // Opened in a gap after a context user, continues into a plain test.
        recorder.testStarted("a.GapOwner");
        recorder.contextUsed();
        recorder.testFinished("a.GapOwner");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.testStarted("a.PlainAfterGap");
        run("a/GapCallbackInPlain");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        // The openers end with the window: another callback of this class has only the class itself.
        recorder.keepStarted(BootRecorder.CALLBACKS);
        run("a/OwnCallbackOfPlain");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.testFinished("a.PlainAfterGap");

        assertEquals(Set.of("a/BeforeFirstCompletesInPlain", "a/CarriedInPlain", "a/StillCarried",
                "a/GapCallbackInPlain"), boot().keySet());
        assertEquals(Set.of("doubt in carried callback"), uncertain());
    }

    /** Precision control: a future that completes inside its own plain test class without a context user stays scoped. */
    @Test
    void aFutureThatCompletesInItsOwnPlainTestStaysScoped() {
        withWindows(() -> {
            CompletableFuture<String> future = new CompletableFuture<>();
            recorder.testStarted("a.PlainOnly");
            ContextLoads.callbackStarted();
            run("a/PlainCallback");
            ContextLoads.callbackReturned(future, "a.Plain.load");
            run("a/PlainCompletion");
            future.complete("ok");
            recorder.testFinished("a.PlainOnly");

            assertEquals(Set.of(), boot().keySet());
            assertEquals(Map.of("a.PlainOnly", Set.of("a/PlainCallback", "a/PlainCompletion")), shard().get("tests"));
            assertEquals(Set.of(), uncertain());
        });
    }

    /** An object whose type implements Spring's delegate interface by name, without Spring on this class path. */
    private static Object fakeDelegate() throws Exception {
        String itf = "org/springframework/test/context/CacheAwareContextLoaderDelegate";
        org.objectweb.asm.ClassWriter iface = new org.objectweb.asm.ClassWriter(0);
        iface.visit(org.objectweb.asm.Opcodes.V17,
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_ABSTRACT
                        | org.objectweb.asm.Opcodes.ACC_INTERFACE,
                itf, null, "java/lang/Object", null);
        iface.visitEnd();
        org.objectweb.asm.ClassWriter impl = new org.objectweb.asm.ClassWriter(0);
        impl.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC, "a/FakeDelegate", null,
                "java/lang/Object", new String[] {itf});
        org.objectweb.asm.MethodVisitor ctor = impl.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V",
                null, null);
        ctor.visitCode();
        ctor.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();
        impl.visitEnd();
        Map<String, byte[]> defined = Map.of(itf.replace('/', '.'), iface.toByteArray(),
                "a.FakeDelegate", impl.toByteArray());
        ClassLoader loader = new ClassLoader(RecorderStateTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = defined.get(name);
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        return loader.loadClass("a.FakeDelegate").getConstructor().newInstance();
    }

    /** A publisher or a future of another kind tells nobody when its value is made. */
    @Test
    void aResultThatCannotBeFollowedIsUncertainOnlyWhereItsWindowIsKept() throws Exception {
        FutureTask<String> pending = new FutureTask<>(() -> "value");
        FutureTask<String> done = new FutureTask<>(() -> "value");
        done.run();
        String text = " returned a java.util.concurrent.Future of the class java.util.concurrent.FutureTask, whose "
                + "value may be made after the method has returned: the recorder cannot follow that";
        withWindows(() -> {
            recorder.testStarted("a.Plain");
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned(pending, "a.Plain.load");
            // Not a window: the bean factory has not asked a scope.
            ContextLoads.pendingStarted(new Object(), "SCOPED_BEAN a.Factory.doGetBean");
            ContextLoads.keepFinished(pending, "SCOPED_BEAN a.Factory.doGetBean");
            recorder.testFinished("a.Plain");
            assertEquals(Set.of(), uncertain());

            recorder.testStarted("a.Kept");
            recorder.contextUsed();
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned(done, "a.Kept.done");
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned("value", "a.Kept.plain");
            ContextLoads.callbackStarted();
            ContextLoads.callbackReturned(pending, "a.Kept.load");
            recorder.testFinished("a.Kept");
            assertEquals(Set.of("The callback a.Kept.load" + text + ". If its library asks the method each time and "
                    + "keeps nothing, name the contract as a.b.Type.method in testGate.policy.perCallCallbacks"),
                    uncertain());
        });
    }

    /** What an object keeps is in the boot set whoever runs, and a message names the method that a cache is asked for. */
    @Test
    void aResultOfAnOperationThatCannotBeFollowedNamesTheOperation() throws Exception {
        FutureTask<String> pending = new FutureTask<>(() -> "value");
        String text = " returned a java.util.concurrent.Future of the class java.util.concurrent.FutureTask, whose "
                + "value may be made after the method has returned: the recorder cannot follow that";
        withWindows(() -> {
            recorder.testStarted("a.Plain");
            ContextLoads.keptStarted("CONVERTER a.Library.find");
            ContextLoads.keepFinished(pending, "CONVERTER a.Library.find");
            ContextLoads.cacheStarted(Object.class.getMethod("toString"), "CACHE a.Aspect.execute");
            ContextLoads.cacheOperations(List.of("an operation that is no eviction"));
            ContextLoads.cachePartStarted("CACHED_METHOD a.Aspect.invokeOperation");
            ContextLoads.keepFinished(pending, "CACHED_METHOD a.Aspect.invokeOperation");
            ContextLoads.keepFinished("CACHE a.Aspect.execute");
            // Spring keeps nothing of a method without operations.
            ContextLoads.cacheStarted(Object.class.getMethod("hashCode"), "CACHE a.Aspect.execute");
            ContextLoads.cacheOperations(null);
            ContextLoads.cachePartStarted("CACHED_METHOD a.Aspect.invokeOperation");
            ContextLoads.keepFinished(pending, "CACHED_METHOD a.Aspect.invokeOperation");
            ContextLoads.keepFinished("CACHE a.Aspect.execute");
            recorder.testFinished("a.Plain");

            assertEquals(Set.of("The operation CONVERTER a.Library.find" + text,
                    "The operation CACHED_METHOD a.Aspect.invokeOperation, for the cached method "
                            + "java.lang.Object.toString," + text), uncertain());
        });
    }

    /** What is uncertain only for the boot set does not disturb a test class that keeps nothing. */
    @Test
    void aDoubtCountsOnlyWhereItsWindowBelongsToTheBootSet() {
        recorder.testStarted("a.Plain");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.uncertainIfKept("callback of a class that keeps nothing");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.containerStarted("own");
        recorder.keepStarted("own");
        recorder.uncertainIfKept("container that ends with its class");
        recorder.keepFinished("own");
        recorder.containerDestroyed("own");
        recorder.uncertainIfKept("test");
        recorder.testFinished("a.Plain");
        recorder.testStarted("a.WithContext");
        recorder.keepStarted(BootRecorder.CALLBACKS);
        recorder.uncertainIfKept("callback");
        recorder.keepFinished(BootRecorder.CALLBACKS);
        recorder.containerStarted("left");
        recorder.keepStarted("left");
        recorder.uncertainIfKept("container");
        recorder.keepFinished("left");
        recorder.keepStarted(BootRecorder.KEPT);
        recorder.uncertainIfKept("object");
        recorder.keepFinished(BootRecorder.KEPT);
        recorder.bootStarted("context");
        recorder.uncertainIfKept("boot");
        recorder.bootFinished("context");
        // Only now does the test class turn out to use a context.
        recorder.contextUsed();
        recorder.testFinished("a.WithContext");

        assertEquals(Set.of("boot", "callback", "container", "object"), uncertain());
    }

    /** The segments of many containers become one, and what was uncertain in each of them stays. */
    @Test
    void aDoubtStaysWhenSegmentsBecomeOne() {
        recorder.testStarted("a.One");
        for (int i = 0; i < 3; i++) {
            recorder.containerStarted("left-" + i, true);
            recorder.keepStarted("left-" + i);
            recorder.uncertainIfKept("doubt " + i);
            recorder.keepFinished("left-" + i);
        }
        recorder.testFinished("a.One");

        assertEquals(Set.of("doubt 0", "doubt 1", "doubt 2"), uncertain());
        // Without that, each container would have its own.
        assertTrue(state.segments() < 6, "segments: " + state.segments());
    }

    private interface Windows {
        void run() throws Exception;
    }

    /** Runs with the calls of the observed classes going to the recorder of this test. */
    private void withWindows(Windows work) {
        ContextLoads before = ContextLoads.current;
        ContextLoads.current = new ContextLoads(recorder);
        try {
            work.run();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            ContextLoads.current = before;
        }
    }

    private long allocatedBy(Runnable work) {
        var thread = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = thread.getCurrentThreadAllocatedBytes();
        work.run();
        return thread.getCurrentThreadAllocatedBytes() - before;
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
        recorder.keepFinished("x");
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
        recording.keepStarted("in the background");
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

    /**
     * The hooks at the end of a JVM run next to each other: Spring closes its contexts while the shard is written. Every
     * test has its result by then, so what they do changes nothing.
     */
    @Test
    void whatHappensAfterTheLastPlanIsNotRecorded() throws Exception {
        RecorderState recording = new RecorderState(":test", new ShardFile(directory, 7));
        recording.agentAttached();
        Path file = directory.resolve("worker-7-1.json");
        recording.planStarted();
        recording.testStarted("a.One");
        recording.testFinished("a.One");
        recording.planFinished();

        recording.keepStarted("a context that closes");
        recording.shutdown();

        assertEquals(List.of(), CanonicalJson.readFile(file).get("contextTests"));
        assertEquals(true, CanonicalJson.readFile(file).get("complete"));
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

    /** Nothing says what the text depends on, so whoever has the version may depend on anything. */
    @Test
    void whoCompilesAVersionOfAClassOrRunsItIsListed() {
        recorder.testStarted("a.One");
        compile("a/Old");
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        run("a/Old");
        recorder.testFinished("a.Two");
        // The first one keeps an object of the version, and the third one calls it.
        recorder.testStarted("a.Three");
        runVersion("a/Old");
        recorder.testFinished("a.Three");

        assertEquals(Set.of("a.One", "a.Three"), shard().get("compilingTests"));
        assertEquals(Set.of(), uncertain());
        assertEquals(Map.of("a.One", Set.of(), "a.Two", Set.of("a/Old"), "a.Three", Set.of()),
                shard().get("tests"));
    }

    /** Otherwise a class that never ran counts as covered, and an edit of it would select only this test. */
    @Test
    void whatAVersionRunsIsNoHitOfTheClass() {
        recorder.testStarted("a.One");
        Map<String, Integer> ids = state.store().registerVersion("a/Old", "digest", List.of("<clinit>()V", "run()V"));
        ids.values().forEach(MethodEntry::hit);
        recorder.testFinished("a.One");

        assertEquals(Set.of("a.One"), shard().get("compilingTests"));
        assertEquals(Map.of("a.One", Set.of()), shard().get("tests"));
        assertEquals(Set.of(), shard().get("initialized"));
        assertEquals(Map.of(), shard().get("boot"));
    }

    @Test
    void aVersionThatIsCompiledBetweenTwoTestClassesIsOfBoth() {
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");
        compile("a/Old");
        recorder.testStarted("a.Two");
        recorder.testFinished("a.Two");
        recorder.testStarted("a.Three");
        recorder.testFinished("a.Three");
        assertEquals(Set.of("a.One", "a.Two"), shard().get("compilingTests"));
        compile("a/Other");

        assertEquals(Set.of("a.One", "a.Two", "a.Three"), shard().get("compilingTests"));
        assertEquals(Set.of(), uncertain());
    }

    /** Every test class can use what was made before the first one. */
    @Test
    void aVersionBeforeTheFirstTestClassIsUncertain() {
        compile("a/Old");
        assertEquals(Set.of(KEPT_VERSION), uncertain());
        recorder.testStarted("a.One");
        recorder.testFinished("a.One");

        assertEquals(Set.of(KEPT_VERSION), uncertain());
        assertEquals(Set.of(), shard().get("compilingTests"));
    }

    /** A context is of no single test class. It does not matter who compiled what runs at its start. */
    @Test
    void aVersionAtTheStartOfAContextIsUncertain() {
        recorder.testStarted("a.One");
        recorder.bootStarted("context");
        compile("a/Old");
        recorder.bootFinished("context");
        assertEquals(Set.of(KEPT_VERSION), uncertain());
        assertEquals(Set.of(), shard().get("compilingTests"));
        compile("a/Other");
        assertEquals(Set.of("a.One"), shard().get("compilingTests"));
        recorder.bootStarted("second");
        runVersion("a/Other");
        recorder.bootFinished("second");

        assertEquals(Set.of(KEPT_VERSION, KEPT_VERSION.replace("a/Old", "a/Other")), uncertain());
    }

    /** What a container made counts for the boot set only if the container is kept. */
    @Test
    void aVersionInAContainerIsUncertainIfTheContainerIsKept() {
        recorder.testStarted("a.One");
        for (String name : List.of("own", "left")) {
            recorder.containerStarted(name);
            recorder.keepStarted(name);
            compile("a/Old");
            recorder.keepFinished(name);
            if (name.equals("own")) {
                recorder.containerDestroyed(name);
                assertEquals(Set.of(), uncertain());
                assertEquals(Set.of("a.One"), shard().get("compilingTests"));
            }
        }
        recorder.testFinished("a.One");

        assertEquals(Set.of(KEPT_VERSION), uncertain());
    }

    @Test
    void versionsStayWhenSegmentsBecomeOne() {
        recorder.testStarted("a.One");
        for (int i = 0; i < 3; i++) {
            recorder.containerStarted("left-" + i, true);
            recorder.keepStarted("left-" + i);
            compile("a/Old" + i);
            recorder.keepFinished("left-" + i);
        }
        recorder.testFinished("a.One");

        assertEquals(3, uncertain().size(), uncertain().toString());
    }

    /** A request that runs at the same time is nothing that the window of another thread could keep. */
    @Test
    void whatARequestRunsIsNoPartOfTheWindowOfAnotherThread() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        for (String window : List.of(BootRecorder.CALLBACKS, BootRecorder.KEPT, "container")) {
            if (window.equals("container")) {
                recorder.containerStarted(window);
            }
            during(window, Wait.NOT, () -> onAThread(() -> request(() -> run("a/Request"))));
            assertEquals(Map.of(), shard().get("boot"), window);
        }
        // The thread itself opens one too.
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> {
            recorder.keepStarted(BootRecorder.CALLBACKS);
            run("a/Own");
            recorder.keepFinished(BootRecorder.CALLBACKS);
            run("a/Request");
        })));
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Own", Set.of("run()V")), shard().get("boot"));
        assertEquals(Map.of("a.One", Set.of("a/Request", "a/Own")), shard().get("tests"));
    }

    /** Nothing says for whom any other thread works. */
    @Test
    void whatAnyOtherThreadRunsBelongsToTheWindow() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> run("a/Worker")));
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Worker", Set.of("run()V")), shard().get("boot"));
    }

    @Test
    void whatTheTestRunsIsNoPartOfTheWindowOfAnotherThread() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> run("a/InTest"));
        assertEquals(Map.of(), shard().get("boot"));
        during(BootRecorder.CALLBACKS, Wait.FOR_A_THREAD, () -> run("a/Awaited"));
        recorder.testFinished("a.One");
        // No test class runs, so the thread can be doing anything.
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> run("a/Between"));

        assertEquals(Set.of("a/Awaited", "a/Between"), ((Map<?, ?>) shard().get("boot")).keySet());
    }

    @Test
    void aRequestThatTheWindowMayWaitForBelongsToIt() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        during(BootRecorder.CALLBACKS, Wait.FOR_A_THREAD, () -> onAThread(() -> request(() -> run("a/Awaited"))));
        during(BootRecorder.CALLBACKS, Wait.FOR_THE_NETWORK, () -> onAThread(() -> request(() -> run("a/Asked"))));
        // It began before the window, but it can write to what the window reads.
        CountDownLatch began = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Thread request = new Thread(() -> request(() -> {
            began.countDown();
            await(go);
            run("a/Before");
        }));
        request.start();
        await(began);
        during(BootRecorder.CALLBACKS, Wait.FOR_THE_NETWORK, () -> {
            go.countDown();
            join(request);
        });
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Awaited", "a/Asked", "a/Before"), ((Map<?, ?>) shard().get("boot")).keySet());
    }

    /** The same method runs before the thread of the window waits, and again while it does. */
    @Test
    void whatWasNoPartOfTheWindowBecomesOneWhenItsThreadWaits() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        AtomicBoolean wait = new AtomicBoolean();
        Thread owner = new Thread(() -> {
            recorder.keepStarted(BootRecorder.CALLBACKS);
            opened.countDown();
            while (!wait.get()) {
                Thread.onSpinWait();
            }
            await(end);
            recorder.keepFinished(BootRecorder.CALLBACKS);
        });
        owner.start();
        await(opened);
        onAThread(() -> request(() -> {
            run("a/Awaited");
            run("a/Before");
            wait.set(true);
            while (owner.getState() != Thread.State.WAITING) {
                Thread.onSpinWait();
            }
            run("a/Awaited");
        }));
        end.countDown();
        join(owner);
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Awaited", Set.of("run()V")), shard().get("boot"));
        assertEquals(Map.of("a.One", Set.of("a/Awaited", "a/Before")), shard().get("tests"));
    }

    /** Neither the innermost call nor the method around it says that a thread stands before a monitor. */
    @Test
    void aRequestThatHoldsTheMonitorOfTheWindowBelongsToIt() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        Object monitor = new Object();
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch held = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            recorder.keepStarted(BootRecorder.CALLBACKS);
            opened.countDown();
            await(held);
            synchronized (monitor) {
                recorder.keepFinished(BootRecorder.CALLBACKS);
            }
        });
        owner.start();
        await(opened);
        onAThread(() -> request(() -> {
            synchronized (monitor) {
                held.countDown();
                while (owner.getState() != Thread.State.BLOCKED) {
                    Thread.onSpinWait();
                }
                run("a/Value");
            }
        }));
        join(owner);
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Value", Set.of("run()V")), shard().get("boot"));
    }

    /** The network is asked again for each call: the first one can come between the question and the wait for the answer. */
    @Test
    void aRequestBelongsToTheWindowAsSoonAsItsThreadReadsTheAnswer() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        CountDownLatch opened = new CountDownLatch(1);
        AtomicBoolean read = new AtomicBoolean();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(server.getInetAddress(), server.getLocalPort());
                Socket answer = server.accept()) {
            Thread owner = new Thread(() -> {
                recorder.keepStarted(BootRecorder.CALLBACKS);
                opened.countDown();
                while (!read.get()) {
                    Thread.onSpinWait();
                }
                assertDoesNotThrow(() -> client.getInputStream().read());
                recorder.keepFinished(BootRecorder.CALLBACKS);
            });
            owner.start();
            await(opened);
            onAThread(() -> request(() -> {
                run("a/Filter");
                read.set(true);
                while (Stream.of(owner.getStackTrace())
                        .noneMatch(frame -> frame.getClassName().startsWith("sun.nio.ch."))) {
                    Thread.onSpinWait();
                }
                run("a/Controller");
            }));
            answer.getOutputStream().write(1);
            join(owner);
        }
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Controller"), ((Map<?, ?>) shard().get("boot")).keySet());
    }

    /** The test completes something, and an action that the window attached to it makes the value of the future. */
    @Test
    void whatRanBeforeAWindowReturnsAFutureBelongsToIt() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        AtomicBoolean made = new AtomicBoolean();
        CountDownLatch opened = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            recorder.keepStarted(BootRecorder.CALLBACKS);
            opened.countDown();
            while (!made.get()) {
                Thread.onSpinWait();
            }
            recorder.keepOthers();
            recorder.keepFinished(BootRecorder.CALLBACKS);
        });
        owner.start();
        await(opened);
        run("a/Value");
        for (int i = 0; i < 9_000; i++) {
            id("a/Many" + i);
        }
        run("a/Later");
        // Other windows open and close meanwhile, which gives the hits another segment.
        recorder.containerStarted("container");
        recorder.keepStarted("container");
        recorder.keepFinished("container");
        recorder.containerDestroyed("container");
        made.set(true);
        join(owner);
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> run("a/Other"));
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Value", "a/Later"), ((Map<?, ?>) shard().get("boot")).keySet());
    }

    /** A thread decides where its hit belongs, and the arrays are replaced by larger ones before it writes. */
    @Test
    void aLateHitBeforeAWindowReturnsAFutureBelongsToIt() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        run("a/Value");
        CountDownLatch made = new CountDownLatch(1);
        CountDownLatch opened = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            recorder.keepStarted(BootRecorder.CALLBACKS);
            opened.countDown();
            await(made);
            recorder.keepOthers();
            recorder.keepFinished(BootRecorder.CALLBACKS);
        });
        owner.start();
        await(opened);
        Hits aside = MethodEntry.current.aside;
        int value = id("a/Late");
        for (int i = 0; i < 9_000; i++) {
            id("a/Many" + i);
        }
        assertNotSame(aside, MethodEntry.current.aside);
        aside.entered[value] = true;
        made.countDown();
        join(owner);
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Late", Set.of("run()V")), shard().get("boot"));
        assertEquals(Map.of("a.One", Set.of("a/Value", "a/Late")), shard().get("tests"));
    }

    /** A thread that asks too often is not worth more questions. */
    @Test
    void afterManyQuestionsTheRestOfARequestBelongsToTheWindow() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> {
            for (int i = 0; i < 10_000; i++) {
                run("a/Often");
            }
            run("a/Rest");
        })));
        recorder.testFinished("a.One");

        assertEquals(Map.of("a/Rest", Set.of("run()V")), shard().get("boot"));
    }

    /** The window of a future has no thread that could be asked, and a boot starts whatever it likes. */
    @Test
    void aRequestDuringABootOrTheWindowOfAFutureBelongsToIt() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        recorder.keepContinues(BootRecorder.CALLBACKS);
        onAThread(() -> request(() -> run("a/Future")));
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> run("a/Both"))));
        recorder.keepCompleted(BootRecorder.CALLBACKS);
        recorder.keepStarted(BootRecorder.KEPT);
        recorder.keepContinues(BootRecorder.KEPT);
        recorder.keepFinished(BootRecorder.KEPT);
        onAThread(() -> request(() -> run("a/Rest")));
        recorder.keepCompleted(BootRecorder.KEPT);
        recorder.bootStarted("context");
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> run("a/Boot"))));
        recorder.bootFinished("context");
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> run("a/After"))));
        recorder.testFinished("a.One");

        assertEquals(Set.of("a/Future", "a/Both", "a/Rest", "a/Boot"), ((Map<?, ?>) shard().get("boot")).keySet());
        assertEquals(Set.of(), uncertain());
    }

    /** The arrays grow while the window is open, and the test class ends in the middle of a request. */
    @Test
    void noHitOfARequestIsLost() throws Exception {
        recorder.testStarted("a.One");
        recorder.contextUsed();
        during(BootRecorder.CALLBACKS, Wait.NOT, () -> onAThread(() -> request(() -> {
            run("a/First");
            for (int i = 0; i < 9_000; i++) {
                id("a/Many" + i);
            }
            run("a/Last");
        })));
        recorder.testFinished("a.One");
        recorder.testStarted("a.Two");
        recorder.contextUsed();
        during(BootRecorder.KEPT, Wait.NOT, () -> onAThread(() -> request(() -> run("a/Last"))));
        recorder.testFinished("a.Two");

        assertEquals(Map.of("a.One", Set.of("a/First", "a/Last"), "a.Two", Set.of("a/Last")), shard().get("tests"));
        assertEquals(Map.of(), shard().get("boot"));
    }

    private enum Wait {
        NOT, FOR_A_THREAD, FOR_THE_NETWORK
    }

    /** Runs the action while another thread has the window open. */
    private void during(String window, Wait wait, Runnable action) throws Exception {
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        AtomicBoolean ended = new AtomicBoolean();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(server.getInetAddress(), server.getLocalPort());
                Socket answer = server.accept()) {
            Thread owner = new Thread(() -> {
                recorder.keepStarted(window);
                opened.countDown();
                if (wait == Wait.FOR_A_THREAD) {
                    await(end);
                } else if (wait == Wait.FOR_THE_NETWORK) {
                    assertDoesNotThrow(() -> client.getInputStream().read());
                } else {
                    while (!ended.get()) {
                        Thread.onSpinWait();
                    }
                }
                recorder.keepFinished(window);
            });
            owner.start();
            await(opened);
            while (wait == Wait.FOR_A_THREAD && owner.getState() != Thread.State.WAITING
                    || wait == Wait.FOR_THE_NETWORK && Stream.of(owner.getStackTrace())
                            .noneMatch(frame -> frame.getClassName().startsWith("sun.nio.ch."))) {
                Thread.onSpinWait();
            }
            action.run();
            ended.set(true);
            end.countDown();
            answer.getOutputStream().write(1);
            join(owner);
        }
    }

    private static void request(Runnable action) {
        ContextLoads.workStarted("");
        try {
            action.run();
        } finally {
            ContextLoads.workFinished("");
        }
    }

    private static void onAThread(Runnable action) {
        Thread thread = new Thread(action);
        thread.start();
        join(thread);
    }

    private static void join(Thread thread) {
        assertDoesNotThrow(() -> thread.join());
    }

    private static void await(CountDownLatch latch) {
        assertDoesNotThrow(() -> latch.await());
    }

    private static final String KEPT_VERSION = "Another version of class a/Old was compiled at run time, and it was "
            + "defined or ran before the first test class or in what a shared context or a library can keep";

    private int compile(String className) {
        return state.store().registerVersion(className, "digest", List.of("run()V")).get("run()V");
    }

    /** The version exists already, and to ask for its id would define it here. */
    private void runVersion(String className) {
        for (int id = 0; ; id++) {
            HitStore.Method method = state.store().method(id);
            if (method.version() && method.className().equals(className)) {
                MethodEntry.hit(id);
                return;
            }
        }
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
