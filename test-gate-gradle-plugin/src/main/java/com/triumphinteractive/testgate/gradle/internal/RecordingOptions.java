package com.triumphinteractive.testgate.gradle.internal;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * Turns parallel execution of JUnit Jupiter off in the test JVMs of a recording: the recorder cannot tell test classes
 * apart that run at the same time in one JVM. An argument provider, because Gradle turns a -D among the JVM arguments
 * into a system property of the task. Providers come last on the command line, and this one is added last, directly
 * before the tests start, so it goes before a value of the build script, and a system property goes before a
 * junit-platform.properties file. Another provider may not set such a property at all. It is not among the compared
 * settings: a gate run does not have it.
 */
final class RecordingOptions implements CommandLineArgumentProvider {

    static final String PROPERTY = "junit.jupiter.execution.parallel.enabled";
    static final String CALLBACKS = "testgate.perCallCallbacks";

    private final String callbacks;

    /** The keywords and literals of Java 21. A name segment of an entry cannot be one of them. */
    private static final Set<String> RESERVED = Set.of("abstract", "assert", "boolean", "break", "byte", "case",
            "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends",
            "false", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "null", "package", "private", "protected", "public", "return",
            "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient",
            "true", "try", "void", "volatile", "while", "_");

    RecordingOptions(Set<String> callbacks) {
        this.callbacks = String.join(",", new TreeSet<>(callbacks));
    }

    /**
     * In a gate run the engine checks the entries before any test runs. In a recording it gets them only with the
     * merge, after the tests, and the recorder gets them as one list with commas. So the plugin checks them before a
     * recording, with the rule of the engine and of the recorder: docs/callback-cases.json is the table that all three
     * are tested against.
     */
    static void requireCallbacks(Set<String> callbacks) {
        for (String entry : new TreeSet<>(callbacks)) {
            if (!isCallback(entry)) {
                throw new GradleException("testGate.policy.perCallCallbacks has the entry '" + entry + "', which is "
                        + "not the binary name of a type, a dot, and a method name or *, for example a.b.Type.method "
                        + "or a.b.Type.*. Every part of the name must be a Java identifier, and nothing else is "
                        + "allowed, also no white space.");
            }
        }
    }

    static boolean isCallback(String entry) {
        int dot = entry.lastIndexOf('.');
        if (dot <= 0 || entry.codePoints().anyMatch(Character::isIdentifierIgnorable)) {
            return false;
        }
        String method = entry.substring(dot + 1);
        if (!method.equals("*") && !isName(method)) {
            return false;
        }
        for (String segment : entry.substring(0, dot).split("\\.", -1)) {
            if (!isName(segment)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isName(String text) {
        if (text.isEmpty() || RESERVED.contains(text) || !Character.isJavaIdentifierStart(text.codePointAt(0))) {
            return false;
        }
        return text.codePoints().allMatch(Character::isJavaIdentifierPart);
    }

    @Override
    public Iterable<String> asArguments() {
        String sequential = "-D" + PROPERTY + "=false";
        return callbacks.isEmpty() ? List.of(sequential) : List.of(sequential, "-D" + CALLBACKS + "=" + callbacks);
    }
}
