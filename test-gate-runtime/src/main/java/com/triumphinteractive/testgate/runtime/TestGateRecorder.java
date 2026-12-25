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
public final class TestGateRecorder implements BootRecorder {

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

    @Override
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
    @Override
    public void bootStarted(String contextId) {
        run(recorder -> recorder.bootStarted(contextId));
    }

    /** Must also be called after a failed boot. */
    @Override
    public void bootFinished(String contextId) {
        run(recorder -> recorder.bootFinished(contextId));
    }

    /**
     * A shared context begins to create something that it keeps, after its boot. Everything until
     * {@link #creationFinished} belongs to the boot set and, unlike in a boot, also to the test classes that run.
     */
    @Override
    public void creationStarted(String contextId) {
        run(recorder -> recorder.creationStarted(contextId));
    }

    @Override
    public void creationFinished(String contextId) {
        run(recorder -> recorder.creationFinished(contextId));
    }

    /** A context really booted, as opposed to a boot window around a mere restart. Only for the statistics. */
    @Override
    public void contextBooted() {
        run(RecorderState::contextBooted);
    }

    /** The boot reported by {@link #contextBooted} was not the first one of its configuration. Only for the statistics. */
    @Override
    public void contextRebooted() {
        run(RecorderState::contextRebooted);
    }

    /** The context cache closed a context because it was full. Only for the statistics. */
    @Override
    public void contextEvicted() {
        run(RecorderState::contextEvicted);
    }

    /** The running test class uses a shared context. Between two test classes, both neighbors count. */
    @Override
    public void contextUsed() {
        run(RecorderState::contextUsed);
    }

    /** The recording cannot become a baseline. */
    @Override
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
