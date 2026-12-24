package com.triumphinteractive.testgate.runtime;

import java.util.function.Consumer;

/**
 * Attributes the methods that ran to test classes and to context boots. All methods are safe to call from any thread and
 * never throw: a failure in the recorder makes the recording uncertain instead of failing a test.
 *
 * <p>Known limits: background work of one test class that is still running during a later one is credited to the later
 * one. Code that runs in another process is not seen. State that tests share within one JVM leaves no trace beyond the
 * classes whose static initializer ran.
 */
public final class TestGateRecorder {

    private static final class Holder {
        static final TestGateRecorder CURRENT =
                new TestGateRecorder(Boolean.getBoolean("testgate.record") ? RecorderState.start() : null);
    }

    private final RecorderState state;

    TestGateRecorder(RecorderState state) {
        this.state = state;
    }

    /** The recorder of this JVM; it does nothing unless {@code testgate.record=true}. */
    public static TestGateRecorder current() {
        return Holder.CURRENT;
    }

    public boolean enabled() {
        return state != null;
    }

    /** @param testClass name of a top-level test class; nested calls for the same class are counted */
    public void testStarted(String testClass) {
        run(recorder -> recorder.testStarted(testClass));
    }

    public void testFinished(String testClass) {
        run(recorder -> recorder.testFinished(testClass));
    }

    /** Ends the running segment. Everything until {@link #bootFinished} belongs to the boot set. */
    public void bootStarted(String contextId) {
        run(recorder -> recorder.bootStarted(contextId));
    }

    /** Must also be called after a failed boot. Ends a boot reported by {@link #bootDetected} as well. */
    public void bootFinished(String contextId) {
        run(recorder -> recorder.bootFinished(contextId));
    }

    /**
     * A boot is already running: the current segment, from its start to its end, belongs to its test class and to the
     * boot set.
     */
    public void bootDetected(String contextId) {
        run(recorder -> recorder.bootDetected(contextId));
    }

    /**
     * Ends the running segment and starts a new one with the same owner. After {@link #bootDetected}, the new segment no
     * longer belongs to the boot set.
     */
    public void endSegment() {
        run(RecorderState::endSegment);
    }

    /** A context really booted, as opposed to a boot window around a mere restart. Only for the statistics. */
    public void contextBooted() {
        run(RecorderState::contextBooted);
    }

    /** The boot reported by {@link #contextBooted} was not the first one of its configuration. Only for the statistics. */
    public void contextRebooted() {
        run(RecorderState::contextRebooted);
    }

    /** The context cache closed a context because it was full. Only for the statistics. */
    public void contextEvicted() {
        run(RecorderState::contextEvicted);
    }

    /**
     * Marks a test class that uses a shared context. The running test class is marked too, because a test can use the
     * configuration of another class.
     */
    public void contextUsed(String testClass) {
        run(recorder -> recorder.contextUsed(testClass));
    }

    /** The recording cannot become a baseline. */
    public void uncertain(String reason) {
        run(recorder -> recorder.uncertain(String.valueOf(reason)));
    }

    void planStarted() {
        run(RecorderState::planStarted);
    }

    void planFinished() {
        run(RecorderState::planFinished);
    }

    RecorderState state() {
        return state;
    }

    private void run(Consumer<RecorderState> action) {
        if (state == null) {
            return;
        }
        try {
            action.accept(state);
        } catch (Throwable e) {
            state.uncertain("Internal error in the recorder: " + e);
        }
    }
}
