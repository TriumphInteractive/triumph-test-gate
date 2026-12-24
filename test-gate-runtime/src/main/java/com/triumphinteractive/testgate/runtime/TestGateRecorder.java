package com.triumphinteractive.testgate.runtime;

/** Compiling stand-in for the recorder; replaced by the implementation of the runtime module at merge. */
public final class TestGateRecorder {

    private static final TestGateRecorder DISABLED = new TestGateRecorder();

    private TestGateRecorder() {
    }

    public static TestGateRecorder current() {
        return DISABLED;
    }

    public boolean enabled() {
        return false;
    }

    public void testStarted(String testClass) {
    }

    public void testFinished(String testClass) {
    }

    public void bootStarted(String contextId) {
    }

    public void bootFinished(String contextId) {
    }

    public void bootDetected(String contextId) {
    }

    public void contextUsed(String testClass) {
    }

    public void uncertain(String reason) {
    }
}
