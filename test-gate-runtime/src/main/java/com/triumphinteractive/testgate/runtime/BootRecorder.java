package com.triumphinteractive.testgate.runtime;

/** The part of {@link TestGateRecorder} that {@link ContextLoads} reports to. */
interface BootRecorder {

    boolean enabled();

    void bootStarted(String contextId);

    void bootFinished(String contextId);

    void creationStarted(String contextId);

    void creationFinished(String contextId);

    void contextBooted();

    void contextRebooted();

    void contextEvicted();

    void contextUsed();

    void uncertain(String reason);
}
