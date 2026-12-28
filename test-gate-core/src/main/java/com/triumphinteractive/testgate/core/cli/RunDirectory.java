package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Snapshot;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The directory that the builds of one gate run in parts share: the plan, and one file for each try of a part. Files
 * are written below {@code staging} and appear under their name in one step, so that a build that is killed leaves
 * nothing that looks like one of them.
 */
final class RunDirectory {

    static final String PLAN = "plan.json";
    private static final String STAGING = "staging";
    private static final Pattern PART = Pattern.compile("part-.+\\.json");
    private static final String OPTION = "testGateRun";

    private final Path directory;

    private RunDirectory(Path directory) {
        this.directory = directory;
    }

    /**
     * What is in the directory.
     *
     * @param parts    names of the files of the parts
     * @param problems what else there is, or what cannot be read
     */
    record Content(SortedSet<String> parts, List<String> problems) {
    }

    /** For a new run. Anything in the directory could be of another one. */
    static RunDirectory empty(Path directory) throws IOException {
        if (Unlinked.exists(directory) && (!Unlinked.isDirectory(directory) || !Unlinked.list(directory).isEmpty())) {
            throw new ConfigurationException(OPTION, directory + " must be missing or an empty directory. Each run "
                    + "needs a directory of its own, so that the files of two runs never mix.");
        }
        return new RunDirectory(directory);
    }

    /** For a run that has started. */
    static RunDirectory of(Path directory) throws IOException {
        if (!Unlinked.isDirectory(directory) || !Unlinked.isFile(directory.resolve(PLAN))) {
            throw new ConfigurationException(OPTION, directory + " must be a directory with the " + PLAN + " of the "
                    + "run, which testGateStartParts writes. A link is not followed.");
        }
        return new RunDirectory(directory);
    }

    Content content() throws IOException {
        SortedSet<String> parts = new TreeSet<>();
        List<String> problems = new ArrayList<>();
        for (Path entry : Unlinked.list(directory)) {
            String name = entry.getFileName().toString();
            try {
                if (name.equals(STAGING) && Unlinked.isDirectory(entry)) {
                    // What a build that was killed left there has never been a file of the run.
                    continue;
                }
                if (!Unlinked.isFile(entry) || !name.equals(PLAN) && !PART.matcher(name).matches()) {
                    problems.add(name + " does not belong into " + directory + ": it has only " + PLAN + ", the files "
                            + "part-<id>.json, and the directory " + STAGING + ". A link is not followed.");
                } else if (!name.equals(PLAN)) {
                    parts.add(name);
                }
            } catch (IOException e) {
                // One that is gone by now, for example. It must not hide the other ones.
                problems.add("Cannot look at " + entry + " (" + e + ").");
            }
        }
        return new Content(parts, problems);
    }

    Path file(String name) {
        return directory.resolve(name);
    }

    Snapshot read(String name) throws IOException {
        return Snapshot.read(file(name));
    }

    /**
     * Takes a name for a new file. Only one build can get it, also if two ask at the same time: writing the file itself
     * replaces what is there, and the result of an earlier try would be gone.
     */
    void reserve(String name) throws IOException {
        Path staging = Files.createDirectories(directory.resolve(STAGING));
        boolean taken = Unlinked.exists(file(name));
        try {
            Files.createFile(staging.resolve(name + ".reserved"));
        } catch (FileAlreadyExistsException e) {
            taken = true;
        }
        if (taken) {
            throw new GateFailedException(List.of(file(name) + " is the file of a try that has already started. Each "
                    + "try has an id of its own, so that it never replaces the result of another one."));
        }
    }

    /**
     * Writes or replaces a file in one step, or not at all. A file system that would delete the old file first is not
     * good enough: the last step would not see that try any more.
     */
    void publish(String name, Map<String, Object> json) throws IOException {
        Path staging = Files.createDirectories(directory.resolve(STAGING));
        Path temporary = Files.createTempFile(staging, name, ".tmp");
        try {
            Files.writeString(temporary, CanonicalJson.write(json));
            Files.move(temporary, file(name), StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            throw new ConfigurationException(OPTION, "The file system of " + directory + " cannot replace a file in "
                    + "one step. Use a directory of another one.");
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
