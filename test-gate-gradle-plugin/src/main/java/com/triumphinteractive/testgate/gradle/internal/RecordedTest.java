package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.file.FileCollection;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.testing.Test;

/** Adds the recorder to one {@code Test} task. */
public final class RecordedTest {

    private static final String RUNTIME_MODULE = "test-gate-runtime";

    private RecordedTest() {
    }

    /** What recording needs to know about the project. */
    public static final class Recorder {

        private final FileCollection runtime;
        private final FileCollection classesDirs;
        private final Set<File> otherArchives;
        private final File shards;
        private final File classesList;
        private final Set<String> callbacks;
        private final TaskRun run;

        /**
         * @param runtime       jars of the recorder
         * @param classesDirs   every class directory of the project
         * @param otherArchives archives that this project builds, apart from the jars of its source sets
         */
        public Recorder(FileCollection runtime, FileCollection classesDirs, Set<File> otherArchives, File shards,
                File classesList, Set<String> callbacks, TaskRun run) {
            RecordingOptions.requireCallbacks(callbacks);
            this.runtime = runtime;
            this.classesDirs = classesDirs;
            this.otherArchives = otherArchives;
            this.shards = shards;
            this.classesList = classesList;
            this.callbacks = callbacks;
            this.run = run;
        }
    }

    /** @param part whether the build records a part of a split recording, which may have nothing of this task */
    public static void configure(Test test, Recorder recorder, ObjectFactory objects, Provider<CurrentBuild> build,
            boolean part) {
        String path = test.getPath();
        ChosenTests.Source chosen = part ? new OfPart(recorder.run, path) : null;
        test.getInputs().property("testGate", "record");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is recording", task -> true);
        TestChecks.setReports(test);
        TestChecks.check(test);
        test.usesService(build);
        // Here and not in the action: the configuration cache stores the class path that the test JVM gets. Nothing
        // else changes: a suite that gets the project as a jar is recorded with that jar, as a gate run runs it.
        // The recorder knows a class of the project by its name and its bytes, wherever it is loaded from.
        test.setClasspath(objects.fileCollection().from(test.getClasspath(), recorder.runtime));
        if (part) {
            // All classes of a part can turn out to have no tests. testGateMergeParts looks at all parts together.
            test.getFailOnNoDiscoveredTests().set(false);
            test.onlyIf("this part of the recording has tests of this task",
                    new ChosenTests.HasTests(chosen, path, recorder.run, build));
        }
        AroundTests.add(test, new Attach(path, recorder, chosen, build), new Finish(recorder.run, chosen));
    }

    private static final class OfPart implements ChosenTests.Source {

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
    }

    private static final class Finish implements Action<Task> {

        private final TaskRun run;
        /** Null in a complete recording. */
        private final ChosenTests.Source chosen;

        Finish(TaskRun run, ChosenTests.Source chosen) {
            this.run = run;
            this.chosen = chosen;
        }

        @Override
        public void execute(Task task) {
            run.afterTests((Test) task, chosen == null ? classFile -> true : chosen.read()::includes, run.id());
        }
    }

    private static final class Attach implements Action<Task> {

        private final String path;
        private final Recorder recorder;
        /** Null in a complete recording. */
        private final ChosenTests.Source chosen;
        private final Provider<CurrentBuild> build;

        Attach(String path, Recorder recorder, ChosenTests.Source chosen, Provider<CurrentBuild> build) {
            this.path = path;
            this.recorder = recorder;
            this.chosen = chosen;
            this.build = build;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            build.get().failIfStopped(path);
            rejectOtherArchives(test);
            recorder.run.beforeTests(test);
            // Only a green run may become a baseline.
            test.setIgnoreFailures(false);
            if (chosen != null) {
                narrow(test);
            }

            List<File> agents = recorder.runtime.getFiles().stream()
                    .filter(file -> file.getName().startsWith(RUNTIME_MODULE)).toList();
            if (agents.size() != 1) {
                throw new GradleException("Expected one " + RUNTIME_MODULE + " jar in testGateRuntime, but found "
                        + agents + ".");
            }
            writeClassesList();
            test.getJvmArgumentProviders().add(new RecordingOptions(recorder.callbacks));
            test.jvmArgs(
                    "-javaagent:" + agents.get(0).getAbsolutePath(),
                    "-Dtestgate.record=true",
                    "-Dtestgate.task=" + path,
                    "-Dtestgate.shards=" + recorder.shards.getAbsolutePath(),
                    "-Dtestgate.classes=" + recorder.classesList.getAbsolutePath());
            test.getLogger().lifecycle("The recording of {} turns parallel execution of JUnit Jupiter off ({}=false): "
                    + "the recorder cannot tell test classes apart that run at the same time in one JVM.", path,
                    RecordingOptions.PROPERTY);
        }

        private void narrow(Test test) {
            ChosenTests tests = chosen.read();
            if (!tests.full()) {
                // The filters of the build script can leave out all classes of this part, and not all of the task.
                test.getFilter().setFailOnNoMatchingTests(false);
            }
            tests.narrow(test);
        }

        private void rejectOtherArchives(Test test) {
            for (File file : test.getClasspath().getFiles()) {
                if (recorder.otherArchives.contains(file)) {
                    throw new GradleException("The test gate cannot record " + path + ": its class path contains "
                            + file + ", which this project builds itself.");
                }
            }
        }

        private void writeClassesList() {
            StringBuilder lines = new StringBuilder();
            for (File directory : recorder.classesDirs.getFiles()) {
                lines.append(directory.getAbsolutePath()).append('\n');
            }
            Path file = recorder.classesList.toPath();
            // What the test JVMs of an earlier recording shared, and what one that was killed left of it.
            for (String suffix : List.of(".supertypes", ".supertypes.tmp")) {
                RunFiles.delete(new File(recorder.classesList + suffix));
            }
            try {
                Files.createDirectories(file.getParent());
                Files.createDirectories(recorder.shards.toPath());
                Files.writeString(file, lines);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write " + file, e);
            }
        }
    }
}
