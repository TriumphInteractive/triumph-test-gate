package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * State of the checkout at one moment.
 *
 * @param headCommit   checked-out commit
 * @param dirty        the files on disk differ from {@code headCommit}. Files that Git ignores never do
 * @param changes      differences from the baseline commit, or from {@code headCommit} without a baseline
 * @param digests      path of each change to the SHA-256 of its content, {@code null} for a deleted file
 * @param ignoredFiles files in the source directories that Git ignores, each with the SHA-256 of its content. No
 *                     commit says anything about them, so they are compared with what the baseline recorded
 */
public record WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
        SortedMap<String, String> digests, SortedMap<String, String> ignoredFiles) {

    private static final Pattern BUILD_OUTPUT = Pattern.compile("^(?:[^/]+/)*?(?:\\.gradle|build)/");

    /** A tree without files that Git ignores. */
    public WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
            SortedMap<String, String> digests) {
        this(headCommit, dirty, changes, digests, new TreeMap<>());
    }

    /**
     * @param baseCommit available commit, or {@code null} to compare with HEAD
     * @param sourceDirs repository-relative source and resource directories
     * @param excluded   files that the gate itself writes while it runs
     * @param gateFiles  files that do not make the working tree dirty
     */
    public static WorkingTree capture(GitRepository git, String baseCommit, Collection<String> sourceDirs,
            Predicate<String> excluded, Predicate<String> gateFiles) throws IOException {
        GitRepository.State state;
        try {
            state = git.capture(baseCommit, sourceDirs);
        } catch (GitRepository.UnreadableFile e) {
            throw new IOException(e.getMessage() + (e.untracked() ? advice(e.path(), sourceDirs) : ""), e);
        }
        List<ChangedFile> changes = new ArrayList<>();
        SortedMap<String, String> digests = new TreeMap<>();
        state.sinceBase().forEach((path, change) -> {
            if (!excluded.test(path)) {
                changes.add(new ChangedFile(path, change.status()));
                digests.put(path, change.digest());
            }
        });
        boolean dirty = state.uncommitted().keySet().stream()
                .anyMatch(path -> !excluded.test(path) && !gateFiles.test(path));
        SortedMap<String, String> ignored = new TreeMap<>(state.ignored());
        ignored.keySet().removeIf(excluded);
        return new WorkingTree(state.head(), dirty, List.copyOf(changes), digests, ignored);
    }

    /**
     * What happened to the files that Git ignores since their content was recorded: one that is new, one that is
     * gone, and one with other content.
     */
    public List<ChangedFile> ignoredChanges(Map<String, String> recorded) {
        Set<String> paths = new TreeSet<>(recorded.keySet());
        paths.addAll(ignoredFiles.keySet());
        List<ChangedFile> changes = new ArrayList<>();
        for (String path : paths) {
            String before = recorded.get(path);
            String now = ignoredFiles.get(path);
            if (!Objects.equals(before, now)) {
                changes.add(new ChangedFile(path, before == null ? ChangedFile.Status.ADDED
                        : now == null ? ChangedFile.Status.DELETED : ChangedFile.Status.MODIFIED));
            }
        }
        return changes;
    }

    /** One digest for the files that Git ignores, as a receipt names them. */
    public static String ignoredFilesDigest(SortedMap<String, String> ignoredFiles) {
        return Digests.sha256(CanonicalJson.write(ignoredFiles));
    }

    /** One digest for the whole change set. */
    public static String changeSetDigest(SortedMap<String, String> digests) {
        return Digests.sha256(CanonicalJson.write(digests));
    }

    /** An untracked file in the way is mostly output of the build. Below a source directory it is not. */
    private static String advice(String path, Collection<String> sourceDirs) {
        if (sourceDirs.stream().anyMatch(dir -> dir.isEmpty() || path.startsWith(dir + "/"))) {
            return "";
        }
        Matcher output = BUILD_OUTPUT.matcher(path);
        return output.find() ? " Add " + output.group() + " to .gitignore."
                : " If a build writes it, add it to .gitignore.";
    }
}
