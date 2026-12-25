package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.specs.Spec;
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
        test.getReports().getJunitXml().getRequired().set(true);
        test.getFailOnNoDiscoveredTests().set(false);
        TestChecks.check(test);
        test.usesService(build);
        test.onlyIf("the test gate selected tests for this task", new HasTests(selection, path, run, build));
        AroundTests.add(test, new ApplySelection(selection, path, run, build),
                new WriteMarker(selection, path, run, build));
    }

    // Plain classes, because the configuration cache of older Gradle versions cannot restore records.
    private static final class HasTests implements Spec<Task> {

        private final File selection;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        HasTests(File selection, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.selection = selection;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            try {
                // First: a plan that knew another task than the one that is there now may be wrong to select nothing.
                // Everything that the task depends on has run by now.
                run.beforeDecision((Test) task);
                return !PlannedTests.read(selection, path).nothingToRun();
            } catch (RuntimeException e) {
                // Gradle says of a condition that fails only that it failed. So the task goes on to the first action
                // of the gate, and that one fails with the reason.
                build.get().stopped(path, e);
                return true;
            }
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
            PlannedTests planned = PlannedTests.read(selection, path);
            run.afterTests((Test) task, planned::includes, planned.planId());
        }
    }
}
