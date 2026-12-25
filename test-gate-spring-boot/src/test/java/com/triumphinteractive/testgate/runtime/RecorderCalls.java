package com.triumphinteractive.testgate.runtime;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Puts a log in the place of the recorder. In this package, because the recorder has no public way to do that. */
public final class RecorderCalls {

    private RecorderCalls() {
    }

    public static void install(boolean enabled, Consumer<String> log) {
        ContextLoads.current = new ContextLoads(new LoggingRecorder(enabled, log, new AtomicInteger(), new AtomicInteger()));
    }

    public static void uninstall() {
        ContextLoads.current = new ContextLoads(TestGateRecorder.current());
    }

    /** What happens at the creation of a test context if it has no delegate that the agent knows. */
    public static void managerCreatedWithoutDelegate() {
        ContextLoads.current.checkManager(new Object() { });
    }

    /** Leaves out the keep windows inside of a boot or of another keep window: every bean of a context has one there. */
    private record LoggingRecorder(boolean enabled, Consumer<String> log, AtomicInteger boots, AtomicInteger keeps)
            implements BootRecorder {

        @Override
        public void bootStarted(String contextId) {
            boots.incrementAndGet();
            log.accept("-> " + contextId);
        }

        @Override
        public void bootFinished(String contextId) {
            boots.decrementAndGet();
            log.accept("<- " + contextId);
        }

        @Override
        public void containerStarted(String container, boolean handedOut) {
        }

        @Override
        public void containerDestroyed(String container) {
        }

        @Override
        public void containerFollows(String container, String other) {
        }

        @Override
        public void keepStarted(String container) {
            if (keeps.getAndIncrement() == 0 && boots.get() == 0) {
                log.accept("+> " + container);
            }
        }

        @Override
        public void keepFinished(String container) {
            if (keeps.decrementAndGet() == 0 && boots.get() == 0) {
                log.accept("<+ " + container);
            }
        }

        @Override
        public void contextBooted() {
            log.accept("booted");
        }

        @Override
        public void contextRebooted() {
            log.accept("rebooted");
        }

        @Override
        public void contextEvicted() {
            log.accept("evicted");
        }

        @Override
        public void contextUsed() {
            log.accept("context used");
        }

        @Override
        public void uncertain(String reason) {
            log.accept("uncertain " + reason);
        }
    }
}
