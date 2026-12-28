package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/** Makes one {@code Test} task follow the plan, or the part of it that this build has. */
public final class GatedTest {

    private GatedTest() {
    }

    /** @param selection the plan of this build, or {@code null} if it runs a part of the plan of another build */
    public static void configure(Test test, File selection, TaskRun run, Provider<CurrentBuild> build) {
        String path = test.getPath();
        ChosenTests.Source chosen = selection == null ? new OfStartedPart(run, path)
                : new OfPlan(selection, path, build);
        // A later plain run has the same inputs otherwise, and would count as up to date after a partial run.
        test.getInputs().property("testGate", "gate");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is active", task -> true);
        TestChecks.setReports(test);
        test.getFailOnNoDiscoveredTests().set(false);
        TestChecks.check(test);
        test.usesService(build);
        test.onlyIf("the test gate selected tests for this task",
                new ChosenTests.HasTests(chosen, path, run, build));
        AroundTests.add(test, new ApplySelection(chosen, path, run, build), new WriteMarker(chosen, path, run, build));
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

        @Override
        public String id() {
            return PlannedTests.planId(selection, build.get());
        }
    }

    /**
     * The state can be of an earlier part. Its tests would run without the file that says that they started, and nobody
     * would hear of a failure.
     */
    private static final class OfStartedPart implements ChosenTests.Source {

        private final TaskRun run;
        private final String path;
        private final ChosenTests.OfPart part;

        OfStartedPart(TaskRun run, String path) {
            this.run = run;
            this.path = path;
            this.part = new ChosenTests.OfPart(run, path);
        }

        @Override
        public ChosenTests read() {
            run.requireStarted(path, "testGatePreparePart");
            return part.read();
        }

        @Override
        public String id() {
            return part.id();
        }
    }

    private static final class ApplySelection implements Action<Task> {

        private final ChosenTests.Source chosen;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        ApplySelection(ChosenTests.Source chosen, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.chosen = chosen;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            build.get().failIfStopped(path);
            run.beforeTests(test);
            // The task that has the last word reads the reports and fails the build. It must also run after a failure.
            test.setIgnoreFailures(true);
            // A selected class can turn out to have no tests. testGateVerify knows which ones may.
            test.getFilter().setFailOnNoMatchingTests(false);
            chosen.read().narrow(test);
        }
    }

    private static final class WriteMarker implements Action<Task> {

        private final ChosenTests.Source chosen;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        WriteMarker(ChosenTests.Source chosen, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.chosen = chosen;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public void execute(Task task) {
            // From here on the build is green only if that task has its say: these tests could not fail it.
            build.get().gatedTestsRan(path);
            run.afterTests((Test) task, chosen.read()::includes, chosen.id());
        }
    }
}
