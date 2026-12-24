package com.triumphinteractive.testgate.runtime;

import java.util.function.Consumer;

/** Puts a log in the place of the recorder. In this package, because the recorder has no public way to do that. */
public final class RecorderCalls {

    private RecorderCalls() {
    }

    public static void install(boolean enabled, Consumer<String> log) {
        ContextLoads.current = new ContextLoads(new LoggingRecorder(enabled, log));
    }

    public static void uninstall() {
        ContextLoads.current = new ContextLoads(TestGateRecorder.current());
    }

    /** What happens at the creation of a test context if no class of Spring looked like a delegate. */
    public static void managerCreatedWithoutDelegate() {
        ContextLoads.current.checkManager(new Object() { }, false);
    }

    private record LoggingRecorder(boolean enabled, Consumer<String> log) implements BootRecorder {

        @Override
        public void bootStarted(String contextId) {
            log.accept("-> " + contextId);
        }

        @Override
        public void bootFinished(String contextId) {
            log.accept("<- " + contextId);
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
