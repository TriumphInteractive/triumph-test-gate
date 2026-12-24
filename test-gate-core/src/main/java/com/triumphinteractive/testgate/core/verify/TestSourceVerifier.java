package com.triumphinteractive.testgate.core.verify;

/** Decides whether an edit to an existing test source file only adds tests. */
public interface TestSourceVerifier {

    /** File extension without the dot, for example {@code groovy}. */
    String extension();

    /** Never throws for source that does not parse: the verdict is then not append-only. */
    Verdict verify(String fileName, String baseSource, String headSource);

    /**
     * @param appendOnly every existing test, fixture, helper, and annotation is unchanged
     * @param reason     what is not append-only; empty if {@code appendOnly}
     */
    record Verdict(boolean appendOnly, String reason) {

        public static Verdict passed() {
            return new Verdict(true, "");
        }

        public static Verdict rejected(String reason) {
            return new Verdict(false, reason);
        }
    }
}
