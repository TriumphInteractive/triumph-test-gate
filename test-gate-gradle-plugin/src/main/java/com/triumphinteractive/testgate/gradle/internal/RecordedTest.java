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
import org.gradle.api.Transformer;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.tasks.testing.Test;
import org.gradle.process.CommandLineArgumentProvider;

/** Adds the recorder to one {@code Test} task. */
public final class RecordedTest {

    private static final String RUNTIME_MODULE = "test-gate-runtime";
    private static final String JUPITER_PARALLEL = "junit.jupiter.execution.parallel.enabled";

    private RecordedTest() {
    }

    /** What recording needs to know about the project. */
    public static final class Recorder {

        private final FileCollection runtime;
        private final FileCollection classesDirs;
        private final OwnFiles own;
        private final Set<File> otherArchives;
        private final File shards;
        private final File classesList;
        private final File state;
        private final File marker;

        /**
         * @param runtime       jars of the recorder
         * @param classesDirs   every class directory of the project
         * @param otherArchives archives that this project builds, apart from the jars of its source sets
         * @param state         what the recording started with
         * @param marker        says that the task finished
         */
        public Recorder(FileCollection runtime, FileCollection classesDirs, OwnFiles own, Set<File> otherArchives,
                File shards, File classesList, File state, File marker) {
            this.runtime = runtime;
            this.classesDirs = classesDirs;
            this.own = own;
            this.otherArchives = otherArchives;
            this.shards = shards;
            this.classesList = classesList;
            this.state = state;
            this.marker = marker;
        }
    }

    public static void configure(Test test, Recorder recorder, ObjectFactory objects) {
        test.getInputs().property("testGate", "record");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is recording", task -> true);
        test.getReports().getJunitXml().getRequired().set(true);
        TestChecks.check(test);
        // Here and not in the action: the configuration cache stores the class path that the test JVM gets.
        // Suites that depend on the project itself get its jar. The recorder knows project classes by their class
        // directory, so classes from the jar would silently stay unrecorded.
        FileCollection original = test.getClasspath();
        test.setClasspath(objects.fileCollection().from(
                original.getElements().map(new ReplaceJars(recorder.own)), recorder.runtime));
        AroundTests.add(test, new Attach(test.getPath(), recorder, original),
                new Finish(recorder.state, recorder.marker, recorder.own));
    }

    /**
     * The recorder cannot tell test classes apart that run at the same time in one JVM. An argument provider, because
     * Gradle turns a -D among the JVM arguments into a system property of the task, and those are settings that the
     * engine compares and that a gate run does not have. Providers come last on the command line, and this one is added
     * last, directly before the tests start, so it goes before a value of the build script and of another provider,
     * and a system property goes before a junit-platform.properties file.
     */
    private static final class SequentialJupiterClasses implements CommandLineArgumentProvider {

        @Override
        public Iterable<String> asArguments() {
            return List.of("-D" + JUPITER_PARALLEL + "=false");
        }
    }

    private static final class ReplaceJars implements Transformer<List<File>, Set<FileSystemLocation>> {

        private final OwnFiles own;

        ReplaceJars(OwnFiles own) {
            this.own = own;
        }

        @Override
        public List<File> transform(Set<FileSystemLocation> files) {
            return own.withDirectoriesForJars(OwnFiles.files(files));
        }
    }

    private static final class Finish implements Action<Task> {

        private final File state;
        private final File marker;
        private final OwnFiles own;

        Finish(File state, File marker, OwnFiles own) {
            this.state = state;
            this.marker = marker;
            this.own = own;
        }

        @Override
        public void execute(Task task) {
            RunState recording = RunState.read(state);
            recording.requireSameSetup((Test) task, own, classFile -> true);
            RunState.writeMarker(marker, recording.id());
        }
    }

    private static final class Attach implements Action<Task> {

        private final String path;
        private final Recorder recorder;
        private final FileCollection original;

        /** @param original the class path of the task as the project set it up, with its jars */
        Attach(String path, Recorder recorder, FileCollection original) {
            this.path = path;
            this.recorder = recorder;
            this.original = original;
        }

        @Override
        public void execute(Task task) {
            Test test = (Test) task;
            TestChecks.check(test);
            // Only a green run may become a baseline.
            test.setIgnoreFailures(false);

            List<File> agents = recorder.runtime.getFiles().stream()
                    .filter(file -> file.getName().startsWith(RUNTIME_MODULE)).toList();
            if (agents.size() != 1) {
                throw new GradleException("Expected one " + RUNTIME_MODULE + " jar in testGateRuntime, but found "
                        + agents + ".");
            }
            rejectOtherArchives(test);
            recorder.own.requireJarsLikeDirectories(original.getFiles(), path);
            writeClassesList();
            test.getJvmArgumentProviders().add(new SequentialJupiterClasses());
            test.jvmArgs(
                    "-javaagent:" + agents.get(0).getAbsolutePath(),
                    "-Dtestgate.record=true",
                    "-Dtestgate.task=" + path,
                    "-Dtestgate.shards=" + recorder.shards.getAbsolutePath(),
                    "-Dtestgate.classes=" + recorder.classesList.getAbsolutePath());
            test.getLogger().lifecycle("The recording of {} turns parallel execution of JUnit Jupiter off ({}=false): "
                    + "the recorder cannot tell test classes apart that run at the same time in one JVM.", path,
                    JUPITER_PARALLEL);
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
