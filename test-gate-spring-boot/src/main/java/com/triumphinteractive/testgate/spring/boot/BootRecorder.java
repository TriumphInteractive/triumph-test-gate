package com.triumphinteractive.testgate.spring.boot;

import com.triumphinteractive.testgate.runtime.TestGateRecorder;

/** The part of {@link TestGateRecorder} that boot isolation uses. */
interface BootRecorder {

    boolean enabled();

    void bootStarted(String contextId);

    void bootFinished(String contextId);

    void bootDetected(String contextId);

    void endSegment();

    void contextBooted();

    void contextRebooted();

    void contextEvicted();

    void contextUsed(String testClass);

    void uncertain(String reason);

    /** Asks for the current recorder on every call, because it may be installed after this class was loaded. */
    enum Current implements BootRecorder {
        INSTANCE;

        @Override
        public boolean enabled() {
            return TestGateRecorder.current().enabled();
        }

        @Override
        public void bootStarted(String contextId) {
            TestGateRecorder.current().bootStarted(contextId);
        }

        @Override
        public void bootFinished(String contextId) {
            TestGateRecorder.current().bootFinished(contextId);
        }

        @Override
        public void bootDetected(String contextId) {
            TestGateRecorder.current().bootDetected(contextId);
        }

        @Override
        public void endSegment() {
            TestGateRecorder.current().endSegment();
        }

        @Override
        public void contextBooted() {
            TestGateRecorder.current().contextBooted();
        }

        @Override
        public void contextRebooted() {
            TestGateRecorder.current().contextRebooted();
        }

        @Override
        public void contextEvicted() {
            TestGateRecorder.current().contextEvicted();
        }

        @Override
        public void contextUsed(String testClass) {
            TestGateRecorder.current().contextUsed(testClass);
        }

        @Override
        public void uncertain(String reason) {
            TestGateRecorder.current().uncertain(reason);
        }
    }
}
