package com.triumphinteractive.testgate.gradle.internal;

import groovy.json.JsonOutput;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;
import org.gradle.jvm.toolchain.JavaInstallationMetadata;
import org.gradle.process.CommandLineArgumentProvider;

/** What decides, apart from the code of the project, which tests a task finds and what they run against. */
public final class TestSetup {

    /** Environment variables from which a JVM takes options, in the environment of a test task. */
    public static final List<String> JVM_OPTION_VARIABLES = JunitOptions.VARIABLES;

    private static final String CLASS = ".class";

    private TestSetup() {
    }

    /**
     * Settings that decide what counts as a test and which tests run, as far as they are values of the task itself.
     * The configuration cache keeps them together with the task, so they are the same for a plan and for the tests.
     */
    public static Map<String, String> settings(Test test, Set<String> compared) {
        Map<String, String> result = new TreeMap<>();
        result.put("includes", sorted(test.getIncludes()));
        result.put("excludes", sorted(test.getExcludes()));
        result.put("filter.includePatterns", sorted(test.getFilter().getIncludePatterns()));
        result.put("filter.excludePatterns", sorted(test.getFilter().getExcludePatterns()));
        result.put("scanForTestClasses", String.valueOf(test.isScanForTestClasses()));
        result.put("enableAssertions", String.valueOf(test.getEnableAssertions()));
        result.put("modularity.inferModulePath", test.getModularity().getInferModulePath().get().toString());
        result.put("defaultCharacterEncoding", String.valueOf(test.getDefaultCharacterEncoding()));
        Map<String, Object> properties = test.getSystemProperties();
        for (String name : compared) {
            if (name.isBlank() || name.contains("=")) {
                throw new GradleException("Give comparedSystemProperties property names without values.");
            }
            if (!name.startsWith("junit.") && properties.containsKey(name)) {
                Object value = properties.get(name);
                result.put("systemProperty." + name, JsonOutput.toJson(value == null ? null : value.toString()));
            }
        }
        if (test.getOptions() instanceof JUnitPlatformOptions options) {
            result.put("framework", "JUnit Platform");
            result.put("includeTags", sorted(options.getIncludeTags()));
            result.put("excludeTags", sorted(options.getExcludeTags()));
            result.put("includeEngines", sorted(options.getIncludeEngines()));
            result.put("excludeEngines", sorted(options.getExcludeEngines()));
        } else {
            result.put("framework", "other");
        }
        return result;
    }

    /**
     * Whether Gradle fails the task in a complete run if it has classes and finds no test in them. The parts of a split
     * recording cannot leave that to Gradle, because one of them may well have only classes without tests.
     *
     * @return the setting of the task for which Gradle does, or an empty text if it does not
     */
    public static String failsWithoutTests(Test test) {
        if (!(test.getFilter().getIncludePatterns().isEmpty() && test.getFilter().getExcludePatterns().isEmpty())) {
            return test.getFilter().isFailOnNoMatchingTests() ? "filter.failOnNoMatchingTests" : "";
        }
        boolean tags = test.getOptions() instanceof JUnitPlatformOptions options
                && !(options.getIncludeTags().isEmpty() && options.getExcludeTags().isEmpty());
        return !tags && test.getFailOnNoDiscoveredTests().getOrElse(false) ? "failOnNoDiscoveredTests" : "";
    }

    /** Only names for the info log. The other values can be secrets. */
    public static Set<String> uncompared(Test test, Set<String> compared) {
        Set<String> names = new TreeSet<>(test.getSystemProperties().keySet());
        names.removeAll(compared);
        names.removeIf(name -> name.startsWith("junit.") || name.startsWith("org.gradle."));
        return names;
    }

    /** The system properties of the task for the JUnit Platform. */
    public static Map<String, String> junitSystemProperties(Test test) {
        return JunitOptions.ofPlatform(test.getSystemProperties());
    }

    /** The JVM arguments of the task that can set a property of the JUnit Platform or that name an argument file. */
    public static List<String> junitArguments(Test test) {
        List<String> arguments = test.getJvmArgs();
        return arguments == null ? List.of() : arguments.stream().filter(JunitOptions::argumentMatters).toList();
    }

    /**
     * The settings with what is known only when the tasks run: the Java that runs the tests, and what the test JVM
     * gets for the JUnit Platform from outside of the settings, where conditions, extensions, and parallel execution
     * are turned on and off. A task without such options has no entry for them.
     *
     * @param options as {@link JunitOptions#read} lists them
     */
    public static Map<String, String> whenRun(Map<String, String> settings, JavaInstallationMetadata java,
            List<String> options) {
        Map<String, String> result = new TreeMap<>(settings);
        result.put("java", java.getJavaRuntimeVersion() + " " + java.getVendor());
        if (!options.isEmpty()) {
            result.put(JunitOptions.NAME, JsonOutput.toJson(options));
        }
        return result;
    }



    /**
     * What a plan was told about the task, read from the task itself while it runs. Only here are the argument
     * providers and the environment of the task known: Gradle asks a provider when the tests start, and reading the
     * environment while the build is configured would fix it in the configuration cache. A plan cannot see either, so
     * neither may say anything about the JUnit Platform that the plan did not get from elsewhere.
     */
    static Map<String, String> discovery(Test test, File projectDir, Set<String> compared) {
        String path = test.getPath();
        for (CommandLineArgumentProvider provider : test.getJvmArgumentProviders()) {
            // Only a recording has it, and it is not among the settings that a gate run is compared with.
            if (provider instanceof RecordingOptions) {
                continue;
            }
            String option = null;
            try {
                for (String argument : provider.asArguments()) {
                    if (JunitOptions.argumentMatters(argument)) {
                        option = argument;
                        break;
                    }
                }
            } catch (RuntimeException e) {
                // A provider can include all its arguments in the exception message.
                throw new GradleException("The test gate cannot ask an argument provider of " + path + " ("
                        + provider.getClass().getName() + ") for its arguments (" + e.getClass().getName()
                        + "). Set junit.* properties with systemProperty.");
            }
            if (option != null) {
                JunitOptions.rejectCallbackOverride(option);
                throw new GradleException("An argument provider of " + path + " (" + provider.getClass().getName()
                        + ") gives the test JVM '" + option + "'. The test gate must know the junit.* system "
                        + "properties and the argument files of a task when it plans the tests, and Gradle asks a "
                        + "provider only when the tests start. Set the property with systemProperty, or name "
                        + "the file with jvmArgs.");
            }
        }
        JavaInstallationMetadata java = test.getJavaLauncher().get().getMetadata();
        boolean openJ9 = JunitOptions.isOpenJ9(java);
        Map<String, Object> environment = test.getEnvironment();
        for (String variable : JunitOptions.VARIABLES) {
            if (!openJ9 && JunitOptions.specificToOpenJ9(variable)) {
                continue;
            }
            String own = environment.get(variable) == null ? null : String.valueOf(environment.get(variable));
            String ofBuild = System.getenv(variable);
            if (!Objects.equals(own, ofBuild)
                    && (JunitOptions.variableMatters(variable, own) || JunitOptions.variableMatters(variable, ofBuild))) {
                throw new GradleException(path + " has its own value of the environment variable " + variable
                        + ", and junit.* system properties or an argument file are in that value or in the value of "
                        + "the build. The test gate takes the variable from the environment of the build when it "
                        + "plans the tests. Set the property with systemProperty, or name the file with jvmArgs.");
            }
        }
        return whenRun(settings(test, compared), java, JunitOptions.read(path, junitSystemProperties(test),
                junitArguments(test), test.getWorkingDir(), projectDir, System::getenv, openJ9));
    }

    /**
     * As a JSON array. The engine compares the settings as text, and a plain list would make two patterns look like
     * one pattern with a comma in it.
     */
    private static String sorted(Collection<String> values) {
        return JsonOutput.toJson(new ArrayList<>(new TreeSet<>(values)));
    }

    /** The class files in the class directories, relative to their directory and with forward slashes. */
    public static SortedSet<String> classFiles(Collection<File> classesDirs) {
        return classFiles(classesDirs, null);
    }

    /** Those of the class files that the task looks at. A pattern can be a closure, so only the files tell. */
    public static SortedSet<String> candidates(Collection<File> classesDirs, Set<File> candidates) {
        return classFiles(classesDirs, candidates);
    }

    private static SortedSet<String> classFiles(Collection<File> classesDirs, Set<File> only) {
        SortedSet<String> result = new TreeSet<>();
        for (File directory : classesDirs) {
            files(directory.toPath()).forEach((name, file) -> {
                if (name.endsWith(CLASS) && (only == null || only.contains(file.toFile()))) {
                    result.add(name);
                }
            });
        }
        return result;
    }

    /**
     * The classes that the task does not look at. Nested classes have entries of their own: a helper can be a candidate
     * although its test is not.
     */
    public static SortedSet<String> excluded(Set<String> classFiles, Set<String> candidates) {
        SortedSet<String> result = new TreeSet<>();
        for (String name : classFiles) {
            if (!candidates.contains(name)) {
                result.add(className(name));
            }
        }
        return result;
    }

    static String className(String classFile) {
        return classFile.substring(0, classFile.length() - CLASS.length()).replace('/', '.');
    }

    /** The files below a directory by their relative path with forward slashes. */
    static SortedMap<String, Path> files(Path directory) {
        SortedMap<String, Path> result = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return result;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            files.filter(Files::isRegularFile).forEach(file ->
                    result.put(directory.relativize(file).toString().replace(File.separatorChar, '/'), file));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + directory, e);
        }
        return result;
    }
}
