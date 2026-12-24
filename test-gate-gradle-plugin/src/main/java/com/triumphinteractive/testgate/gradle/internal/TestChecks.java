package com.triumphinteractive.testgate.gradle.internal;

import java.lang.reflect.InvocationTargetException;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;

/** Rejects test task settings that would make a plan or a recording meaningless. */
final class TestChecks {

    private TestChecks() {
    }

    static void check(Test test) {
        if (!(test.getOptions() instanceof JUnitPlatformOptions)) {
            throw new GradleException("The test gate supports only the JUnit Platform. Call useJUnitPlatform() on "
                    + test.getPath() + ", or leave the task out of testGate.testTasks.");
        }
        if (!test.getReports().getJunitXml().getRequired().get()) {
            throw new GradleException("The test gate needs the JUnit XML report of " + test.getPath() + ".");
        }
        // Both properties are newer than the oldest supported Gradle version, or still incubating.
        if (property(test, "getDryRun") instanceof Provider<?> dryRun && Boolean.TRUE.equals(dryRun.getOrNull())) {
            throw new GradleException(test.getPath() + " is a dry run and would not execute any test.");
        }
        if (property(test, "getTestDefinitionDirs") instanceof FileCollection definitions && !definitions.isEmpty()) {
            throw new GradleException("The test gate does not support tests that are not classes. "
                    + test.getPath() + " has testDefinitionDirs.");
        }
    }

    private static Object property(Test test, String getter) {
        try {
            return Test.class.getMethod(getter).invoke(test);
        } catch (NoSuchMethodException e) {
            return null;
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new GradleException("The test gate cannot inspect " + test.getPath(), e);
        }
    }
}
