package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.gradle.api.GradleException;

/**
 * The places from which the JVM of a test task can get {@code junit.*} system properties, which the JUnit Platform
 * reads its configuration from: they decide which tests are found and run.
 *
 * <p>Nothing here knows which value wins or what a comment is. Each place is searched as text, in a fixed order, and
 * everything that mentions such a property is listed as it stands, twice if it is there twice. A run compares the
 * lists, so any difference counts. The places: the variables from which a JVM takes options, the system properties of
 * the task, its JVM arguments, and the argument files that one of these names ({@code @file}, or
 * {@code -XX:VMOptionsFile=}). Of a file, each line that mentions such a property is kept whole, and no other line.
 * Of a variable that mentions one, the words that do and the digest of its value are kept.
 *
 * <p>Files are read when this is called. A plan calls it in its task action, after the tasks that it depends on, and
 * a test task when Gradle asks its conditions and directly before and after its tests.
 */
public final class JunitOptions {

    /** The name of the list among the settings of a test task. */
    static final String NAME = "junitOptions";

    private static final String PROPERTY = "junit.";
    private static final String OPTION = "-D" + PROPERTY;
    private static final String VM_OPTIONS_FILE = "-XX:VMOptionsFile=";
    /** The java command reads argument files only from here and from its command line. */
    private static final String WITH_ARGUMENT_FILES = "JDK_JAVA_OPTIONS";
    private static final List<String> BEFORE_COMMAND_LINE = List.of("JAVA_TOOL_OPTIONS", WITH_ARGUMENT_FILES);
    private static final String AFTER_COMMAND_LINE = "_JAVA_OPTIONS";

    /** Environment variables from which a JVM takes options. */
    public static final List<String> VARIABLES = List.of("JAVA_TOOL_OPTIONS", WITH_ARGUMENT_FILES, AFTER_COMMAND_LINE);

    private final String task;
    private final File workingDir;
    private final Path projectDir;
    private final List<String> found = new ArrayList<>();

    private JunitOptions(String task, File workingDir, File projectDir) {
        this.task = task;
        this.workingDir = workingDir;
        this.projectDir = projectDir.toPath();
    }

    /**
     * @param task             path of the test task, for messages
     * @param systemProperties the system properties of the task whose names start with {@code junit.}
     * @param jvmArgs          the JVM arguments of the task, or at least those that {@link #argumentMatters}
     * @param workingDir       where the test JVM starts, which a relative name of an argument file refers to
     * @param environment      gives the value of an environment variable of the test JVM, or null
     * @throws GradleException if an argument file that the JVM would read is not there or cannot be read
     */
    public static List<String> read(String task, Map<String, String> systemProperties, List<String> jvmArgs,
            File workingDir, File projectDir, UnaryOperator<String> environment) {
        JunitOptions options = new JunitOptions(task, workingDir, projectDir);
        for (String variable : BEFORE_COMMAND_LINE) {
            options.variable(variable, environment.apply(variable));
        }
        new TreeMap<>(systemProperties).forEach((name, value) -> options.found.add("systemProperty: " + name + "="
                + value));
        for (String argument : jvmArgs) {
            if (mentionsProperty(argument)) {
                options.found.add("jvmArgs: " + argument);
            }
            // One argument is one word, whatever is in it.
            options.follow(argument, true, "jvmArgs", true);
        }
        options.variable(AFTER_COMMAND_LINE, environment.apply(AFTER_COMMAND_LINE));
        return options.found;
    }

    /** Whether a JVM argument can set such a property or names a file. */
    public static boolean argumentMatters(String argument) {
        return mentionsProperty(argument) || file(argument, true) != null;
    }

    /** Whether the value of one of the variables can set such a property or names a file. */
    static boolean variableMatters(String value) {
        return value != null
                && (mentionsProperty(value) || words(value).stream().anyMatch(word -> file(word, true) != null));
    }

    /** The system properties of a task that belong to the JUnit Platform, as text. */
    static Map<String, String> ofPlatform(Map<String, Object> systemProperties) {
        Map<String, String> result = new TreeMap<>();
        systemProperties.forEach((name, value) -> {
            if (name.startsWith(PROPERTY)) {
                result.put(name, String.valueOf(value));
            }
        });
        return result;
    }

    /**
     * A variable can hold anything, so its value is not kept: only the words that mention such a property, for the
     * reader, and the digest of the value, for the comparison. Where an option ends is not looked for, so any other
     * value of a variable that mentions such a property counts.
     */
    private void variable(String name, String value) {
        if (value == null) {
            return;
        }
        String source = "environment " + name;
        if (mentionsProperty(value)) {
            List<String> mentions = words(value).stream().filter(JunitOptions::mentionsProperty).toList();
            found.add(source + ": " + String.join(" ", mentions) + " (SHA-256 of the value: "
                    + Digests.ofText(value) + ")");
        }
        for (String word : words(value)) {
            follow(word, name.equals(WITH_ARGUMENT_FILES), source, true);
        }
    }

    /** The lines of an argument file that mention such a property, and the files that it names. */
    private void lines(String text, String source) {
        for (String line : text.split("\\R")) {
            if (mentionsProperty(line)) {
                found.add(source + ": " + line.strip());
            }
            for (String word : words(line)) {
                // An argument file can name a file with options of the JVM, which cannot name another one.
                follow(word, false, source, false);
            }
        }
    }

    private void follow(String word, boolean argumentFiles, String source, boolean direct) {
        String name = file(word, argumentFiles);
        if (name == null) {
            return;
        }
        File file = new File(name).isAbsolute() ? new File(name) : new File(workingDir, name);
        if (!file.isFile()) {
            if (direct) {
                // The JVM would not start either. And a file that a task writes later could say anything.
                throw new GradleException("The test gate cannot read the argument file " + file + ", which " + source
                        + " of " + task + " names: there is no such file. It must know the junit.* options in that "
                        + "file before the tests are planned. If a task writes the file, let testGatePlan and "
                        + "testGatePrepareRecording depend on that task. A name with a space in it is not understood.");
            }
            // A line in a file can be a comment, so nothing fails here. The file counts once it is there.
            return;
        }
        String content;
        try {
            // One byte is one character, so that a file in any encoding can be read and compared.
            content = Files.readString(file.toPath(), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new GradleException("The test gate cannot read the argument file " + file + ", which " + source
                    + " of " + task + " names and which may set junit.* system properties.", e);
        }
        lines(content, "file " + shown(file));
    }

    /** The same on every machine for a file of the project. */
    private String shown(File file) {
        Path path = file.toPath().toAbsolutePath().normalize();
        return path.startsWith(projectDir) ? projectDir.relativize(path).toString().replace(File.separatorChar, '/')
                : file.getName();
    }

    /** With quotes and escapes or without: the JVM takes them away before it reads the option. */
    private static boolean mentionsProperty(String text) {
        return unquoted(text).replace("\\", "").contains(OPTION);
    }

    /** The name of the file that a word of the options names, or null. */
    private static String file(String word, boolean argumentFiles) {
        String plain = unquoted(word);
        if (plain.startsWith(VM_OPTIONS_FILE)) {
            return plain.substring(VM_OPTIONS_FILE.length());
        }
        return argumentFiles && plain.startsWith("@") && !plain.startsWith("@@") && plain.length() > 1
                ? plain.substring(1) : null;
    }

    private static List<String> words(String text) {
        return List.of(text.strip().split("\\s+"));
    }

    private static String unquoted(String text) {
        return text.replace("\"", "").replace("'", "");
    }
}
