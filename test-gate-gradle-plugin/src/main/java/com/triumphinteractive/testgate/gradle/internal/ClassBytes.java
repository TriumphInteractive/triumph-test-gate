package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.gradle.api.GradleException;

/**
 * The files in the class directories of the project as they were directly before the engine read them for the graph.
 * The graph and the recorder know the code of the project by these directories, and a class path names them without
 * a digest, so nothing else would notice a file there that is replaced under its name after the graph: the tests
 * would run code that the plan knows nothing about, and the plan would find nothing changed.
 */
public final class ClassBytes {

    private static final int SHOWN_DIFFERENCES = 5;

    /** Directory to the files below it, by their relative path, each with its SHA-256. */
    private final Map<Path, SortedMap<String, String>> directories = new LinkedHashMap<>();

    /** @param directories the class directories that the engine is about to read */
    public ClassBytes(Collection<File> directories, Digests digests) {
        for (File directory : directories) {
            SortedMap<String, String> files = new TreeMap<>();
            TestSetup.files(directory.toPath()).forEach((name, file) -> files.put(name, digests.ofFile(file)));
            this.directories.put(directory.toPath(), files);
        }
    }

    /**
     * @param who      the task that asks
     * @param complete whether a file that was not there counts. Nothing writes there between the graph and the plan;
     *                 a test may add a file later.
     */
    public void requireSame(String who, Digests digests, boolean complete) {
        List<String> changes = new ArrayList<>();
        directories.forEach((directory, before) -> {
            before.forEach((name, digest) -> {
                Path file = directory.resolve(name);
                if (!Files.isRegularFile(file)) {
                    changes.add(name + " is gone");
                } else if (!digest.equals(digests.ofFile(file))) {
                    changes.add(name + " has other content");
                }
            });
            if (complete) {
                TestSetup.files(directory).keySet().stream().filter(name -> !before.containsKey(name))
                        .forEach(name -> changes.add(name + " is new"));
            }
        });
        if (changes.isEmpty()) {
            return;
        }
        int more = changes.size() - SHOWN_DIFFERENCES;
        throw new GradleException("The class directories of the project changed after testGateGraph had read them: "
                + String.join(", ", changes.subList(0, Math.min(changes.size(), SHOWN_DIFFERENCES)))
                + (more > 0 ? ", and " + more + " more" : "") + ". " + who + " cannot go on: the graph describes other "
                + "code than the tests run. A task that writes into a class directory must run before the classes "
                + "task of its source set ends. Tests may add files there, but must not change or delete one.");
    }
}
