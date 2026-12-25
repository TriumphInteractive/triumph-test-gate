package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipFile;
import org.gradle.api.GradleException;
import org.gradle.api.Transformer;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;

/**
 * What a test class path has from the project itself and from the test gate. Everything else counts as a library of
 * the task. A recording and a gate run must agree on that, or the gate would see a changed class path in every run.
 */
public final class OwnFiles {

    // The jar task writes it, so it is in no directory.
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final int SHOWN_DIFFERENCES = 5;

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

    /**
     * A jar of the project stands for the directories that it is built from: a recording runs with them in its place,
     * and the compared class path leaves it out. That is only right while the jar holds what they hold. A jar that
     * leaves classes out, moves them to other packages, or has more than they have makes the tests run against
     * something else than the graph and the recorder describe.
     *
     * @param classpath the class path as the project set it up
     */
    void requireJarsLikeDirectories(Iterable<File> classpath, String task) {
        for (File file : classpath) {
            List<File> built = jars.get(file);
            if (built == null || !file.isFile()) {
                continue;
            }
            List<String> differences = differences(file, built);
            if (!differences.isEmpty()) {
                int more = differences.size() - SHOWN_DIFFERENCES;
                throw new GradleException("The test gate cannot follow " + task + ": its class path has "
                        + file.getName() + " of this project, and that jar is not a plain copy of the class and "
                        + "resource directories that it is built from: "
                        + String.join(", ", differences.subList(0, Math.min(differences.size(), SHOWN_DIFFERENCES)))
                        + (more > 0 ? ", and " + more + " more" : "") + ". The test gate knows the code of the "
                        + "project by those directories, so the tests would run against something else than it "
                        + "reasons about. Give the task the directories in place of the jar (sourceSets.main.output "
                        + "for the main source set), or build the jar without excludes, renames, and added files.");
            }
        }
    }

    private static List<String> differences(File jar, List<File> directories) {
        SortedMap<String, Long> expected = new TreeMap<>();
        for (File directory : directories) {
            TestSetup.files(directory.toPath()).forEach((name, path) -> {
                if (!name.equals(MANIFEST)) {
                    expected.putIfAbsent(name, checksum(path));
                }
            });
        }
        SortedMap<String, Long> actual = new TreeMap<>();
        try (ZipFile zip = new ZipFile(jar)) {
            zip.stream().filter(entry -> !entry.isDirectory() && !entry.getName().equals(MANIFEST))
                    .forEach(entry -> actual.putIfAbsent(entry.getName(), entry.getCrc()));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + jar, e);
        }
        List<String> result = new ArrayList<>();
        expected.forEach((name, checksum) -> {
            if (!actual.containsKey(name)) {
                result.add(name + " is not in the jar");
            } else if (!actual.get(name).equals(checksum)) {
                result.add(name + " has other content in the jar");
            }
        });
        actual.keySet().stream().filter(name -> !expected.containsKey(name))
                .forEach(name -> result.add(name + " is only in the jar"));
        return result;
    }

    private static long checksum(Path file) {
        CRC32 checksum = new CRC32();
        try (InputStream in = new CheckedInputStream(Files.newInputStream(file), checksum)) {
            in.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        return checksum.getValue();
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
