package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.gradle.api.GradleException;
import org.gradle.jvm.toolchain.JavaInstallationMetadata;

/**
 * List each argument that sets a JUnit property in source order, including duplicates. Do not decide which wins.
 * Nothing of a different argument, even one that contains the text "-Djunit.", belongs in a run or a baseline.
 */
public final class JunitOptions {

    static final String NAME = "junitOptions";
    private static final String PROPERTY = "junit.";
    private static final String OPTION = "-D" + PROPERTY;
    private static final String VM_OPTIONS_FILE = "-XX:VMOptionsFile=";
    private static final String JDK = "JDK_JAVA_OPTIONS";
    private static final String TOOL = "JAVA_TOOL_OPTIONS";
    private static final String LAST = "_JAVA_OPTIONS";
    private static final String OPENJ9 = "OPENJ9_JAVA_OPTIONS";
    private static final String IBM = "IBM_JAVA_OPTIONS";
    private static final String J9_FILE = "-Xoptionsfile";
    public static final List<String> VARIABLES = List.of(TOOL, JDK, OPENJ9, IBM, LAST);

    private final String task;
    private final File workingDir;
    private final Path projectDir;
    private final boolean openJ9;
    private final List<String> found = new ArrayList<>();

    private JunitOptions(String task, File workingDir, File projectDir, boolean openJ9) {
        this.task = task;
        this.workingDir = workingDir;
        this.projectDir = projectDir.toPath();
        this.openJ9 = openJ9;
    }

    public static boolean isOpenJ9(JavaInstallationMetadata java) {
        return java.getJvmVersion().toLowerCase(Locale.ROOT).contains("openj9")
                || java.isCurrentJvm() && System.getProperty("java.vm.name").contains("OpenJ9");
    }

    static boolean specificToOpenJ9(String variable) {
        return variable.equals(OPENJ9) || variable.equals(IBM);
    }

    /** Read at execution time, after the tasks that can write argument files, and again around the tests. */
    public static List<String> read(String task, Map<String, String> systemProperties, List<String> jvmArgs,
            File workingDir, File projectDir, UnaryOperator<String> environment, boolean openJ9) {
        JunitOptions options = new JunitOptions(task, workingDir, projectDir, openJ9);
        options.variable(TOOL, environment.apply(TOOL));
        options.variable(JDK, environment.apply(JDK));
        if (openJ9) {
            options.variable(OPENJ9, environment.apply(OPENJ9));
            options.variable(IBM, environment.apply(IBM));
        }
        new TreeMap<>(systemProperties).forEach((name, value) -> options.found.add("systemProperty: " + name + "="
                + value));
        // Gradle already gives us one argument at a time, including any spaces in its value.
        options.arguments(jvmArgs, "jvmArgs", true, true);
        options.variable(LAST, environment.apply(LAST));
        return options.found;
    }

    public static boolean argumentMatters(String argument) {
        return callbackOverride(argument) || argument.startsWith(OPTION)
                || argument.startsWith(VM_OPTIONS_FILE) || argumentFile(argument)
                || argument.equals("--disable-@files") || argument.startsWith(J9_FILE);
    }

    private static boolean callbackOverride(String argument) {
        return argument.equals("-D" + RecordingOptions.CALLBACKS)
                || argument.startsWith("-D" + RecordingOptions.CALLBACKS + "=");
    }

    static void rejectCallbackOverride(String argument) {
        if (callbackOverride(argument)) {
            throw new GradleException("Only the test gate may set " + RecordingOptions.CALLBACKS
                    + ". Use testGate.policy.perCallCallbacks so the engine can check the recording policy.");
        }
    }

    private static boolean argumentFile(String argument) {
        return argument.startsWith("@") && !argument.startsWith("@@") && argument.length() > 1;
    }

    static boolean variableMatters(String name, String value) {
        return value != null && variableWords(name, value).stream().anyMatch(JunitOptions::argumentMatters);
    }

    static Map<String, String> ofPlatform(Map<String, Object> systemProperties) {
        Map<String, String> result = new TreeMap<>();
        systemProperties.forEach((name, value) -> {
            rejectCallbackOverride("-D" + name);
            if (name.startsWith(PROPERTY)) {
                result.put(name, String.valueOf(value));
            }
        });
        return result;
    }

    private void variable(String name, String value) {
        if (value != null) {
            arguments(variableWords(name, value), "environment " + name, name.equals(JDK), true);
        }
    }

    private static List<String> variableWords(String name, String value) {
        // OpenJ9 documents blank-delimited options, without a grammar for escaped or quoted blanks.
        if (specificToOpenJ9(name) && (value.contains("\"") || value.contains("'") || value.contains("\\"))) {
            throw unreadable("environment " + name);
        }
        return split(value, false, "environment " + name);
    }

    private void arguments(List<String> arguments, String source, boolean launcher, boolean vm) {
        for (String argument : arguments) {
            rejectCallbackOverride(argument);
            if (argument.startsWith(OPTION)) {
                found.add(source + ": " + argument);
            } else if (launcher && argumentFile(argument)) {
                follow(argument.substring(1), source, true);
            } else if (argument.startsWith(VM_OPTIONS_FILE)) {
                if (!vm) {
                    throw unreadable(source);
                }
                follow(argument.substring(VM_OPTIONS_FILE.length()), source, false);
            } else if (argument.equals("--disable-@files") || openJ9 && argument.startsWith(J9_FILE)) {
                throw unreadable(source);
            }
        }
    }

    private void follow(String name, String source, boolean launcherFile) {
        File file = new File(name).isAbsolute() ? new File(name) : new File(workingDir, name);
        if (!file.isFile()) {
            throw new GradleException("The test gate cannot read the argument file " + file + ", which " + source
                    + " of " + task + " names: there is no such file. It must know the junit.* options in that "
                    + "file before the tests are planned. If a task writes the file, let testGatePlan and "
                    + "testGatePrepareRecording depend on that task. Otherwise use systemProperty.");
        }
        String content;
        try {
            // Preserve each byte for comparison, independently of the charset of the build JVM.
            content = Files.readString(file.toPath(), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new GradleException("The test gate cannot read the argument file " + file + ", which " + source
                    + " of " + task + " names. Set junit.* options with systemProperty.", e);
        }
        Path path = file.toPath().toAbsolutePath().normalize();
        String shown = path.startsWith(projectDir)
                ? projectDir.relativize(path).toString().replace(File.separatorChar, '/') : file.getName();
        String origin = "file " + shown;
        // An @file can name a VMOptionsFile. The launcher does not recursively expand @files.
        arguments(split(content, launcherFile, origin), origin, false, launcherFile);
    }

    /**
     * The launcher (@file) and VM (environment and VMOptionsFile) both join adjacent quoted and unquoted
     * parts. Only @files have comments, escapes inside quotes, and continued lines. Reject ambiguous syntax
     * without quoting any input in the error: a nearby option may contain a secret.
     */
    private static List<String> split(String text, boolean launcherFile, String source) {
        if (text.indexOf(0) >= 0) {
            throw unreadable(source);
        }
        List<String> result = new ArrayList<>();
        StringBuilder argument = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (launcherFile && (c == '\n' || c == '\r')) {
                    throw unreadable(source);
                } else if (launcherFile && c == '\\') {
                    if (++i == text.length()) {
                        throw unreadable(source);
                    }
                    char next = text.charAt(i);
                    if (next == '\n' || next == '\r') {
                        while (i + 1 < text.length() && space(text.charAt(i + 1), true)) {
                            i++;
                        }
                    } else {
                        argument.append(switch (next) {
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            case 'f' -> '\f';
                            case 't' -> '\t';
                            default -> next;
                        });
                    }
                } else {
                    argument.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (launcherFile && c == '#') {
                if (!argument.isEmpty()) {
                    throw unreadable(source);
                }
                while (i + 1 < text.length() && text.charAt(i + 1) != '\n' && text.charAt(i + 1) != '\r') {
                    i++;
                }
            } else if (space(c, launcherFile)) {
                if (!argument.isEmpty()) {
                    result.add(argument.toString());
                    argument.setLength(0);
                }
            } else {
                argument.append(c);
            }
        }
        if (quote != 0) {
            throw unreadable(source);
        }
        if (!argument.isEmpty()) {
            result.add(argument.toString());
        }
        return result;
    }

    private static boolean space(char c, boolean launcherFile) {
        return " \t\n\r\f".indexOf(c) >= 0 || !launcherFile && c == 11;
    }

    private static GradleException unreadable(String source) {
        return new GradleException("The test gate cannot reliably read the JVM options in " + source
                + ". Set junit.* properties with systemProperty instead.");
    }
}
