package com.triumphinteractive.testgate.core.verify;

import java.util.Locale;
import java.util.Optional;

/** Finds the verifier for a test source file. */
public final class TestSourceVerifiers {

    private TestSourceVerifiers() {
    }

    /** Empty for a language that cannot be verified, Kotlin included: the caller must escalate. */
    public static Optional<TestSourceVerifier> forFile(String path) {
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        return switch (dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "java" -> Optional.of(new JavaTestSourceVerifier());
            case "groovy" -> Optional.of(new GroovyTestSourceVerifier());
            default -> Optional.empty();
        };
    }
}
