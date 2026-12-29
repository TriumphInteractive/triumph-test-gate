package com.triumphinteractive.testgate.runtime;

import java.lang.ref.WeakReference;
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

    /** @param suiteClass name of a top-level class that runs other test classes as its members */
    public void suiteStarted(String suiteClass) {
        run(recorder -> recorder.suiteStarted(suiteClass));
    }

    /**
     * An initializer of the test class runs before the test platform reports the start of the class.
     *
     * @return the test class that it belongs to, for {@link #testFinished}: a running suite, or the class itself
     */
    public String initializerStarted(String testClass) {
        if (state != null) {
            try {
                return state.initializerStarted(testClass);
            } catch (Throwable e) {
                state.uncertain("Internal error in the recorder: " + Failures.text(e));
            }
        }
        return testClass;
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
     * A container, which is a bean factory or an application context, makes something for the first time. It counts as
     * kept by somebody, and what it makes as part of the boot set, unless {@link #containerDestroyed} follows before a
     * test class ends: then the test class that ran had it for itself. A container that was never announced is kept.
     *
     * <p>The TestContext framework hands a context to the test classes that ask for it, and the recorder sees that.
     * Nothing says who reads another container, for example one in a static field. So while such a container is kept
     * and has not been destroyed, every test class counts as a user of it.
     *
     * @param handedOut the container is part of a context that the TestContext framework loads
     */
    @Override
    public void containerStarted(String container, boolean handedOut) {
        run(recorder -> recorder.containerStarted(container, handedOut));
    }

    /**
     * The same with the container itself. If it is left at the end of the test class and nothing reaches it or what it
     * made when the next one starts, or when the test plan ends, no later test class can read it: it counts as
     * destroyed in time.
     */
    @Override
    public void containerStarted(String container, boolean handedOut, WeakReference<Object> object) {
        run(recorder -> recorder.containerStarted(container, handedOut, object));
    }

    @Override
    public void containerMade(String container, Object object) {
        run(recorder -> recorder.containerMade(container, object));
    }

    /** A container that nothing hands out. */
    public void containerStarted(String container) {
        containerStarted(container, false);
    }

    @Override
    public void containerDestroyed(String container) {
        run(recorder -> recorder.containerDestroyed(container));
    }

    /** The first container ends when the second one does, or never if that is null: a Spring Boot application and its context. */
    @Override
    public void containerFollows(String container, String other) {
        run(recorder -> recorder.containerFollows(container, other));
    }

    /**
     * A container begins to make something that it keeps. Everything until {@link #keepFinished}, on all threads, belongs
     * to the test classes that run and, if the container is kept, to the boot set.
     */
    @Override
    public void keepStarted(String container) {
        // Without an object for the call: a library may call a callback for every row of a result.
        if (state != null) {
            try {
                state.keepStarted(container);
            } catch (Throwable e) {
                state.uncertain("Internal error in the recorder: " + Failures.text(e));
            }
        }
    }

    @Override
    public void keepFinished(String container) {
        if (state != null) {
            try {
                state.keepFinished(container);
            } catch (Throwable e) {
                state.uncertain("Internal error in the recorder: " + Failures.text(e));
            }
        }
    }

    @Override
    public void keepOthers() {
        run(RecorderState::keepOthers);
    }

    @Override
    public void keepContinues(String container) {
        run(recorder -> recorder.keepContinues(container));
    }

    @Override
    public void keepCompleted(String container) {
        run(recorder -> recorder.keepCompleted(container));
    }

    /** A context really booted, as opposed to a boot window around a mere restart. Only for the statistics. */
    @Override
    public void contextBooted() {
        run(RecorderState::contextBooted);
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

    @Override
    public void uncertainIfKept(String reason) {
        run(recorder -> recorder.uncertainIfKept(String.valueOf(reason)));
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
            state.uncertain("Internal error in the recorder: " + Failures.text(e));
        }
    }
}
