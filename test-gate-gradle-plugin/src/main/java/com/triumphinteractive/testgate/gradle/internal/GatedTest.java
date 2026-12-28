package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/** Makes one {@code Test} task follow the plan. */
public final class GatedTest {

    private GatedTest() {
    }

    public static void configure(Test test, File selection, TaskRun run, Provider<CurrentBuild> build) {
        String path = test.getPath();
        // A later plain run has the same inputs otherwise, and would count as up to date after a partial run.
        test.getInputs().property("testGate", "gate");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is active", task -> true);
        TestChecks.setReports(test);
        test.getFailOnNoDiscoveredTests().set(false);
        TestChecks.check(test);
        test.usesService(build);
        test.onlyIf("the test gate selected tests for this task",
                new ChosenTests.HasTests(new OfPlan(selection, path, build), path, run, build));
        AroundTests.add(test, new ApplySelection(selection, path, run, build),
                new WriteMarker(selection, path, run, build));
    }

    // Plain classes, because the configuration cache of older Gradle versions cannot restore records.
    private static final class OfPlan implements ChosenTests.Source {

        private final File selection;
        private final String path;
        private final Provider<CurrentBuild> build;

        OfPlan(File selection, String path, Provider<CurrentBuild> build) {
            this.selection = selection;
            this.path = path;
            this.build = build;
        }

        @Override
        public ChosenTests read() {
            return PlannedTests.read(selection, path, build.get());
        }
    }

    private static final class ApplySelection implements Action<Task> {

        private final File selection;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        ApplySelection(File selection, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.selection = selection;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            build.get().failIfStopped(path);
            run.beforeTests(test);
            // testGateVerify reads the reports and fails the build. It must also run after a failure.
            test.setIgnoreFailures(true);
            // A selected class can turn out to have no tests. testGateVerify knows which ones may.
            test.getFilter().setFailOnNoMatchingTests(false);
            PlannedTests.read(selection, path, build.get()).narrow(test);
        }
    }

    private static final class WriteMarker implements Action<Task> {

        private final File selection;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        WriteMarker(File selection, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.selection = selection;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public void execute(Task task) {
            // From here on the build is green only if testGateVerify has its say: these tests could not fail it.
            build.get().gatedTestsRan(path);
            PlannedTests planned = PlannedTests.read(selection, path, build.get());
            run.afterTests((Test) task, planned::includes, planned.planId());
        }
    }
}
