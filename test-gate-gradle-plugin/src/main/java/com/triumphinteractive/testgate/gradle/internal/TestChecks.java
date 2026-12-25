package com.triumphinteractive.testgate.gradle.internal;

import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.TreeSet;
import org.gradle.api.GradleException;
import org.gradle.api.file.FileCollection;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;

/** Rejects test task settings that would make a plan or a recording meaningless. */
final class TestChecks {

    private TestChecks() {
    }

    /**
     * Called when the task graph is ready, so that a wrong setup fails before anything is compiled, and again before
     * and after the tests, because an action of the user can still change the task.
     */
    static void check(Test test) {
        if (!(test.getOptions() instanceof JUnitPlatformOptions)) {
            throw new GradleException("The test gate supports only the JUnit Platform. Call useJUnitPlatform() on "
                    + test.getPath() + ", or leave the task out of testGate.testTasks.");
        }
        if (!test.getReports().getJunitXml().getRequired().get()) {
            throw new GradleException("The test gate needs the JUnit XML report of " + test.getPath() + ".");
        }
        // The patterns of --tests are not among the public filters. A build script can set them, too, and the option
        // can name a task of an included build, whose start parameter does not show it.
        if (!(property(test.getFilter(), "getCommandLineIncludePatterns") instanceof Collection<?> patterns)) {
            throw new GradleException("The test gate cannot tell whether --tests narrows " + test.getPath()
                    + " with this version of Gradle.");
        }
        if (!patterns.isEmpty()) {
            throw new GradleException("--tests, or testNameIncludePatterns in a build script, does not work together "
                    + "with the test gate: " + test.getPath() + " would run only " + new TreeSet<>(patterns)
                    + ". The plan decides which tests run, and a recording must be complete.");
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

    private static Object property(Object owner, String getter) {
        try {
            return owner.getClass().getMethod(getter).invoke(owner);
        } catch (NoSuchMethodException e) {
            return null;
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new GradleException("The test gate cannot inspect " + owner, e);
        }
    }
}
