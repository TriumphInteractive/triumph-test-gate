package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.beans.Introspector;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.gradle.api.jvm.ModularitySpec;
import org.gradle.api.tasks.testing.AbstractTestTask;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.TestFilter;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;
import org.gradle.process.JavaForkOptions;
import org.gradle.process.ProcessForkOptions;

/** Review new public test and fork settings when the Gradle API used to build the plugin changes. */
class TestPropertiesTest {

    // Includes derived views of the same inputs. The launcher supplies the version and vendor, the candidate
    // files reveal closures, and the framework must have JUnit Platform options.
    private static final Set<String> COMPARED = Set.of(
            "testClassesDirs", "candidateClassFiles", "classpath", "includes", "excludes", "scanForTestClasses",
            "filter", "includePatterns", "excludePatterns", "testFramework", "testFrameworkProperty", "options",
            "includeTags", "excludeTags", "includeEngines", "excludeEngines", "javaLauncher", "javaVersion",
            "enableAssertions", "modularity", "inferModulePath", "defaultCharacterEncoding");

    // Refused, or managed directly by the gate. Failure switches only matter when a run is already red or
    // the gate reconciles its inventory. Logs and result locations do not select tests.
    private static final Set<String> CONTROLLED_OR_IRRELEVANT = Set.of(
            "testNameIncludePatterns", "dryRun", "testDefinitionDirs", "ignoreFailures", "failFast",
            "failOnNoMatchingTests", "failOnNoDiscoveredTests", "binaryResultsDirectory", "reports", "testLogging");

    // Resource limits, debugging and worker reuse do not filter classes. Tests depending on available memory,
    // timing, worker identity, order or shared state are outside the model. A failing worker fails the build.
    private static final Set<String> RESOURCES = Set.of(
            "minHeapSize", "maxHeapSize", "debug", "debugOptions", "forkEvery", "maxParallelForks");

    // Section 5. Compare junit.* options (including files relative to workingDir) and explicitly named task
    // properties. Other values can be secrets. Custom launch scripts, boot classes and tests conditioned
    // on other process settings or files in the working directory are not covered.
    private static final Set<String> LIMITED = Set.of(
            "systemProperties", "jvmArgs", "allJvmArgs", "jvmArgumentProviders", "environment",
            "workingDir", "workingDirectory", "executable", "bootstrapClasspath");

    @org.junit.jupiter.api.Test
    void everyPublicTestOrForkPropertyHasADecision() {
        Set<String> actual = new TreeSet<>();
        // Stop before the general-purpose Task API. Include write-only properties and the nested discovery APIs.
        for (Class<?> type : List.of(Test.class, AbstractTestTask.class, JavaForkOptions.class, ProcessForkOptions.class,
                JUnitPlatformOptions.class, TestFilter.class, ModularitySpec.class)) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                String name = method.getName();
                if (method.getParameterCount() == 0 && name.matches("(get|is)[A-Z].*")
                        || method.getParameterCount() == 1 && name.matches("set[A-Z].*")) {
                    actual.add(Introspector.decapitalize(name.replaceFirst("^(get|is|set)", "")));
                }
            }
        }
        Set<String> expected = new TreeSet<>();
        for (Set<String> reviewed : List.of(COMPARED, CONTROLLED_OR_IRRELEVANT, RESOURCES, LIMITED)) {
            expected.addAll(reviewed);
        }
        assertEquals(expected, actual, "Review added or removed test properties for TestSetup");
    }
}
