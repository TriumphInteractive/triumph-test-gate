package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import java.util.Optional;

/** TEMPORARY: replaced by {@code TestSourceVerifiers} at integration. Rejects every edit of an existing test. */
final class TemporaryVerifiers {

    private TemporaryVerifiers() {
    }

    static Optional<TestSourceVerifier> forFile(String path) {
        return Optional.empty();
    }
}
