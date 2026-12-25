package com.triumphinteractive.testgate.gradle.internal;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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

    RecordingOptions(Set<String> callbacks) {
        this.callbacks = String.join(",", new TreeSet<>(callbacks));
    }

    @Override
    public Iterable<String> asArguments() {
        String sequential = "-D" + PROPERTY + "=false";
        return callbacks.isEmpty() ? List.of(sequential) : List.of(sequential, "-D" + CALLBACKS + "=" + callbacks);
    }
}
