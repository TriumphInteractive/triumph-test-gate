package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.testing.Test;

/** Makes one {@code Test} task follow the plan. */
public final class GatedTest {

    // Plain classes, because the configuration cache of older Gradle versions cannot restore these records.
    private GatedTest() {
    }

    public static void configure(Test test, File selection, File marker) {
        String path = test.getPath();
        // A later plain run has the same inputs otherwise, and would count as up to date after a partial run.
        test.getInputs().property("testGate", "gate");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is active", task -> true);
        test.getReports().getJunitXml().getRequired().set(true);
        test.getFailOnNoDiscoveredTests().set(false);
        test.onlyIf("the test gate selected tests for this task", new HasTests(selection, path));
        test.doFirst("applyTestGateSelection", new ApplySelection(selection, path));
        test.doLast("writeTestGateMarker", new WriteMarker(selection, path, marker));
    }

    private static final class HasTests implements Spec<Task> {

        private final File selection;
        private final String path;

        HasTests(File selection, String path) {
            this.selection = selection;
            this.path = path;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            return !PlannedTests.read(selection, path).nothingToRun();
        }
    }

    private static final class ApplySelection implements Action<Task> {

        private final File selection;
        private final String path;

        ApplySelection(File selection, String path) {
            this.selection = selection;
            this.path = path;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            TestChecks.check(test);
            // testGateVerify reads the reports and fails the build. It must also run after a failure.
            test.setIgnoreFailures(true);
            // A selected class can turn out to have no tests. testGateVerify knows which ones may.
            test.getFilter().setFailOnNoMatchingTests(false);
            PlannedTests planned = PlannedTests.read(selection, path);
            if (!planned.full()) {
                // An exclusion, because it can only narrow what the user's own patterns and filters let through.
                test.exclude(element -> !element.isDirectory()
                        && !planned.includes(element.getRelativePath().getPathString()));
            }
        }
    }

    private static final class WriteMarker implements Action<Task> {

        private final File selection;
        private final String path;
        private final File marker;

        WriteMarker(File selection, String path, File marker) {
            this.selection = selection;
            this.path = path;
            this.marker = marker;
        }

        @Override
        public void execute(Task task) {
            try {
                Files.createDirectories(marker.toPath().getParent());
                Files.writeString(marker.toPath(), PlannedTests.read(selection, path).planId());
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write " + marker, e);
            }
        }
    }
}
