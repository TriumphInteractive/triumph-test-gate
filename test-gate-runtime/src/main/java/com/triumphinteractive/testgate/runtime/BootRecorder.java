package com.triumphinteractive.testgate.runtime;

import java.lang.ref.WeakReference;

/** The part of {@link TestGateRecorder} that {@link ContextLoads} reports to. */
interface BootRecorder {

    /** The container of what an object keeps that nothing sees end. It counts as kept. */
    String KEPT = "kept";

    /**
     * The container of what a library may keep of a callback. Kept if the test class uses something that is kept: then
     * the library may live as long as that.
     */
    String CALLBACKS = "callbacks";

    boolean enabled();

    void bootStarted(String contextId);

    void bootFinished(String contextId);

    /** @param handedOut the TestContext framework hands the container to the test classes, so it is known who uses it */
    void containerStarted(String container, boolean handedOut);

    /** @param object the container, so that its end shows without {@link #containerDestroyed} once nothing reaches it */
    default void containerStarted(String container, boolean handedOut, WeakReference<Object> object) {
        containerStarted(container, handedOut);
    }

    /** The container made an object that it keeps, and that may outlive it: somebody can have put it elsewhere. */
    default void containerMade(String container, Object object) {
    }

    void containerDestroyed(String container);

    void containerFollows(String container, String other);

    void keepStarted(String container);

    void keepFinished(String container);

    /** One more window of the container begins, which some thread ends with {@link #keepCompleted}: that of a future. */
    default void keepContinues(String container) {
        keepStarted(container);
    }

    default void keepCompleted(String container) {
        keepFinished(container);
    }

    /** The open windows return something whose value another thread may have made: what other threads ran is theirs. */
    default void keepOthers() {
    }

    void contextBooted();

    void contextEvicted();

    void contextUsed();

    void uncertain(String reason);

    /**
     * Something happened that makes the recording uncertain only if what runs now belongs to the boot set. In a window
     * that turns out to keep nothing, it was the business of the test class alone.
     */
    void uncertainIfKept(String reason);
}
