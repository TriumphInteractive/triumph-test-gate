package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Transformer;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;

/**
 * What a test class path has from the project itself and from the test gate. Everything else counts as a library of
 * the task. A recording and a gate run must agree on that, or the gate would see a changed class path in every run.
 */
public final class OwnFiles {

    private final Set<File> directories;
    private final Map<File, List<File>> jars;
    private final FileCollection recorder;

    /**
     * @param directories class and resource directories that the graph knows
     * @param jars        jar of a source set to the directories that it was built from
     * @param recorder    jars of the recorder; empty in a gate run, which does not need them
     */
    public OwnFiles(Set<File> directories, Map<File, List<File>> jars, FileCollection recorder) {
        // Plain collections: the configuration cache stores this object with the actions of the test tasks.
        this.directories = new HashSet<>(directories);
        this.jars = new HashMap<>(jars);
        this.recorder = recorder;
    }

    /** As {@link #libraries(Iterable)}, without asking for the files before their tasks have run. */
    public Provider<List<File>> librariesOf(FileCollection classpath) {
        return classpath.getElements().map(new Libraries(this));
    }

    /**
     * A jar of the project counts as the directories that it was built from, as in a recording, which puts them in its
     * place. So a directory that is in the jar, but unknown to the graph, is a library in both kinds of run.
     */
    List<File> libraries(Iterable<File> classpath) {
        Set<File> own = new HashSet<>(directories);
        own.addAll(recorder.getFiles());
        List<File> result = new ArrayList<>();
        for (File file : withDirectoriesForJars(classpath)) {
            if (!own.contains(file)) {
                result.add(file);
            }
        }
        return result;
    }

    /** The order decides which of two classes with one name wins, so the directories take the place of their jar. */
    List<File> withDirectoriesForJars(Iterable<File> classpath) {
        List<File> result = new ArrayList<>();
        for (File file : classpath) {
            result.addAll(jars.getOrDefault(file, List.of(file)));
        }
        return result;
    }

    static List<File> files(Set<FileSystemLocation> locations) {
        return locations.stream().map(FileSystemLocation::getAsFile).toList();
    }

    private static final class Libraries implements Transformer<List<File>, Set<FileSystemLocation>> {

        private final OwnFiles own;

        Libraries(OwnFiles own) {
            this.own = own;
        }

        @Override
        public List<File> transform(Set<FileSystemLocation> classpath) {
            return own.libraries(files(classpath));
        }
    }
}
