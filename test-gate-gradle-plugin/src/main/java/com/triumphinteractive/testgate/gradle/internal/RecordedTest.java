package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.Transformer;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.model.ObjectFactory;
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
        private final Map<File, List<File>> ownJars;
        private final Set<File> otherArchives;
        private final File shards;
        private final File classesList;
        private final File state;
        private final File marker;
        private final FileCollection own;

        /**
         * @param runtime      jars of the recorder
         * @param classesDirs  every class directory of the project
         * @param ownJars      jar of a source set to the directories that it was built from
         * @param otherArchives other archives that this project builds
         * @param state        what the recording started with
         * @param marker       says that the task finished
         * @param own          what the class path has from the project itself and from the test gate
         */
        public Recorder(FileCollection runtime, FileCollection classesDirs,
                Map<File, List<File>> ownJars, Set<File> otherArchives, File shards, File classesList, File state,
                File marker, FileCollection own) {
            this.runtime = runtime;
            this.classesDirs = classesDirs;
            this.ownJars = ownJars;
            this.otherArchives = otherArchives;
            this.shards = shards;
            this.classesList = classesList;
            this.state = state;
            this.marker = marker;
            this.own = own;
        }
    }

    public static void configure(Test test, Recorder recorder, ObjectFactory objects) {
        test.getInputs().property("testGate", "record");
        test.getOutputs().upToDateWhen(task -> false);
        test.getOutputs().doNotCacheIf("the test gate is recording", task -> true);
        test.getReports().getJunitXml().getRequired().set(true);
        // Here and not in the action: the configuration cache stores the class path that the test JVM gets.
        // Suites that depend on the project itself get its jar. The recorder knows project classes by their class
        // directory, so classes from the jar would silently stay unrecorded. The order decides which of two equal
        // names wins, so the directories take the place of the jar.
        FileCollection original = test.getClasspath();
        test.setClasspath(objects.fileCollection().from(
                original.getElements().map(new ReplaceJars(recorder.ownJars)), recorder.runtime));
        test.doFirst("attachTestGateRecorder", new Attach(test.getPath(), recorder));
        test.doLast("finishTestGateRecording", new Finish(recorder.state, recorder.marker, recorder.own));
    }

    private static final class ReplaceJars implements Transformer<List<File>, Set<FileSystemLocation>> {

        private final Map<File, List<File>> ownJars;

        ReplaceJars(Map<File, List<File>> ownJars) {
            this.ownJars = ownJars;
        }

        @Override
        public List<File> transform(Set<FileSystemLocation> files) {
            List<File> result = new ArrayList<>();
            for (FileSystemLocation file : files) {
                result.addAll(ownJars.getOrDefault(file.getAsFile(), List.of(file.getAsFile())));
            }
            return result;
        }
    }

    private static final class Finish implements Action<Task> {

        private final File state;
        private final File marker;
        private final FileCollection own;

        Finish(File state, File marker, FileCollection own) {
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

        Attach(String path, Recorder recorder) {
            this.path = path;
            this.recorder = recorder;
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
            writeClassesList();
            test.jvmArgs(
                    "-javaagent:" + agents.get(0).getAbsolutePath(),
                    "-Dtestgate.record=true",
                    "-Dtestgate.task=" + path,
                    "-Dtestgate.shards=" + recorder.shards.getAbsolutePath(),
                    "-Dtestgate.classes=" + recorder.classesList.getAbsolutePath());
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
