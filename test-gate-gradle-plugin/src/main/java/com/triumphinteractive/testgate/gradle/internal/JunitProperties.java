package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.testing.Test;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * The {@code junit.*} system properties that the JVM of a test task gets, from every place that can set one. The JUnit
 * Platform reads its configuration from them, so they decide which tests are found and run.
 *
 * <p>In the order in which the JVM reads them, so that the last value wins as it does there: {@code JAVA_TOOL_OPTIONS}
 * and {@code JDK_JAVA_OPTIONS} in the environment of the task, which come before the command line; the system
 * properties of the task; its JVM arguments; its argument providers in their order; and {@code _JAVA_OPTIONS}, which
 * the JVM reads last. An argument file ({@code @file}, or {@code -XX:VMOptionsFile=}) is read in its place. Nothing
 * else of the arguments is kept.
 */
final class JunitProperties {

    private static final String PREFIX = "junit.";
    private static final String OPTION = "-D" + PREFIX;
    private static final String VM_OPTIONS_FILE = "-XX:VMOptionsFile=";
    private static final List<String> BEFORE_COMMAND_LINE = List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS");
    private static final String AFTER_COMMAND_LINE = "_JAVA_OPTIONS";
    static final List<String> VARIABLES = List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", AFTER_COMMAND_LINE);

    private final SortedMap<String, String> values = new TreeMap<>();
    private final File workingDir;

    private JunitProperties(File workingDir) {
        this.workingDir = workingDir;
    }

    static SortedMap<String, String> of(Test test) {
        JunitProperties result = new JunitProperties(test.getWorkingDir());
        Map<String, Object> environment = test.getEnvironment();
        for (String variable : BEFORE_COMMAND_LINE) {
            result.add(words(environment.get(variable)), true);
        }
        test.getSystemProperties().forEach((name, value) -> {
            if (name.startsWith(PREFIX)) {
                result.values.put(name, String.valueOf(value));
            }
        });
        List<String> arguments = test.getJvmArgs();
        result.add(arguments == null ? List.of() : arguments, true);
        for (CommandLineArgumentProvider provider : test.getJvmArgumentProviders()) {
            // Only a recording has it, and it is not among the settings that a gate run is compared with.
            if (provider instanceof SequentialJupiterClasses) {
                continue;
            }
            Iterable<String> provided;
            try {
                provided = provider.asArguments();
            } catch (RuntimeException e) {
                throw new GradleException("The test gate must know the junit.* system properties of " + test.getPath()
                        + " before it decides which tests run, but an argument provider of the task ("
                        + provider.getClass().getName() + ") cannot give its arguments yet: " + e.getMessage()
                        + ". Give the task what the provider needs while the build is configured, or set junit.* "
                        + "properties with systemProperty.", e);
            }
            result.add(provided, true);
        }
        result.add(words(environment.get(AFTER_COMMAND_LINE)), true);
        return result.values;
    }

    /** @param files whether an argument can name a file with more arguments, which such a file itself cannot */
    private void add(Iterable<String> arguments, boolean files) {
        for (String argument : arguments) {
            if (argument.startsWith(OPTION)) {
                int equals = argument.indexOf('=');
                values.put(argument.substring(2, equals < 0 ? argument.length() : equals),
                        equals < 0 ? "" : argument.substring(equals + 1));
            } else if (files && (argument.startsWith(VM_OPTIONS_FILE)
                    || argument.startsWith("@") && !argument.startsWith("@@"))) {
                File file = new File(argument.substring(argument.startsWith("@") ? 1 : VM_OPTIONS_FILE.length()));
                add(words(read(file.isAbsolute() ? file : new File(workingDir, file.getPath()))), false);
            }
        }
    }

    /** A file that is not there yet is read again directly before the tests, where a difference fails the task. */
    private static String read(File file) {
        try {
            return file.isFile() ? Files.readString(file.toPath()) : null;
        } catch (IOException e) {
            throw new GradleException("The test gate cannot read the JVM argument file " + file + ", which may set "
                    + "junit.* system properties.", e);
        }
    }

    /** Splits at white space outside of quotes, as the JVM does with these variables and with argument files. */
    static List<String> words(Object text) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        StringBuilder word = new StringBuilder();
        boolean open = false;
        char quote = 0;
        for (char c : String.valueOf(text).toCharArray()) {
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    word.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                open = true;
            } else if (Character.isWhitespace(c)) {
                if (open) {
                    result.add(word.toString());
                    word.setLength(0);
                    open = false;
                }
            } else {
                word.append(c);
                open = true;
            }
        }
        if (open) {
            result.add(word.toString());
        }
        return result;
    }
}
