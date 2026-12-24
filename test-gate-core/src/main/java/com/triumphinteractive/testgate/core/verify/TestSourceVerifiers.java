package com.triumphinteractive.testgate.core.verify;

import java.util.Locale;
import java.util.Optional;

/** Finds the verifier for a test source file. */
public final class TestSourceVerifiers {

    private TestSourceVerifiers() {
    }

    /** Like {@link #forFile(String, ProjectClasses)}, but strict where the meaning of a name depends on other files. */
    public static Optional<TestSourceVerifier> forFile(String path) {
        return forFile(path, null);
    }

    /**
     * Empty for a language that cannot be verified, Kotlin included: the caller must escalate.
     *
     * @param classes of the project before and after the edit, or {@code null} if they are not known
     */
    public static Optional<TestSourceVerifier> forFile(String path, ProjectClasses classes) {
        String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        return switch (dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "java" -> Optional.of(new JavaTestSourceVerifier(classes));
            case "groovy" -> Optional.of(new GroovyTestSourceVerifier(classes));
            default -> Optional.empty();
        };
    }
}
