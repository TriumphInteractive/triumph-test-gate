package com.triumphinteractive.testgate.runtime;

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

    void containerDestroyed(String container);

    void containerFollows(String container, String other);

    void keepStarted(String container);

    void keepFinished(String container);

    void contextBooted();

    void contextRebooted();

    void contextEvicted();

    void contextUsed();

    void uncertain(String reason);

    /**
     * Something happened that makes the recording uncertain only if what runs now belongs to the boot set. In a window
     * that turns out to keep nothing, it was the business of the test class alone.
     */
    void uncertainIfKept(String reason);
}
