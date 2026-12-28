package com.triumphinteractive.testgate.gradle.internal;

import org.gradle.api.Task;
import org.gradle.api.provider.Provider;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.testing.Test;

/** Which tests of one test task belong to a run: those of a plan, or those of one part of a run or recording. */
interface ChosenTests {

    /** Everything, also tests that nobody named. */
    boolean full();

    boolean nothingToRun();

    /** @param classFile path of a class file relative to its class directory, with forward slashes */
    boolean includes(String classFile);

    /** Takes every other class file out of the task. */
    default void narrow(Test test) {
        if (!full()) {
            // An exclusion, because it can only narrow what the user's own patterns and filters let through.
            test.exclude(element -> !element.isDirectory()
                    && !includes(element.getRelativePath().getPathString()));
        }
    }

    /** Known only when the task runs. An implementation is a part of the task that the configuration cache stores. */
    interface Source {

        ChosenTests read();

        /** What the execution marker of the task gets: the id of the plan, of the recording, or of the part. */
        String id();
    }

    /** What the state of the run says that this build has. */
    // A plain class, because the configuration cache of older Gradle versions cannot restore records.
    final class OfPart implements Source {

        private final TaskRun run;
        private final String path;

        OfPart(TaskRun run, String path) {
            this.run = run;
            this.path = path;
        }

        @Override
        public ChosenTests read() {
            return run.assigned(path);
        }

        @Override
        public String id() {
            return run.id();
        }
    }

    /** Skips a task that the run gives nothing, after the task has compared its complete setup. */
    // A plain class, because the configuration cache of older Gradle versions cannot restore records.
    final class HasTests implements Spec<Task> {

        private final Source chosen;
        private final String path;
        private final TaskRun run;
        private final Provider<CurrentBuild> build;

        HasTests(Source chosen, String path, TaskRun run, Provider<CurrentBuild> build) {
            this.chosen = chosen;
            this.path = path;
            this.run = run;
            this.build = build;
        }

        @Override
        public boolean isSatisfiedBy(Task task) {
            try {
                // First: a run that knew another task than the one that is there now may be wrong to give it nothing.
                // Everything that the task depends on has run by now.
                run.beforeDecision((Test) task);
                return !chosen.read().nothingToRun();
            } catch (RuntimeException e) {
                // Gradle says of a condition that fails only that it failed. So the task goes on to the first action
                // of the gate, and that one fails with the reason.
                build.get().stopped(path, e);
                return true;
            }
        }
    }
}
