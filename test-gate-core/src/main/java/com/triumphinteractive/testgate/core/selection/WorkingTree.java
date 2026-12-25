package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * State of the checkout at one moment.
 *
 * @param headCommit  checked-out commit
 * @param dirty       Git sees a difference between the files on disk and {@code headCommit}
 * @param changes     every file that differs from the baseline, or from {@code headCommit} without a baseline: what
 *                    Git reports, and after {@link #comparedWith} also what the source directories show
 * @param digests     path of each change that Git reports to the SHA-256 of its content, {@code null} for a deleted
 *                    file
 * @param sourceFiles every file of the source and resource directories with the SHA-256 of its bytes
 * @param localFiles  those of {@code sourceFiles} that {@code headCommit} does not contain
 */
public record WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
        SortedMap<String, String> digests, SortedMap<String, String> sourceFiles, SortedSet<String> localFiles) {

    private static final Pattern BUILD_OUTPUT = Pattern.compile("^(?:[^/]+/)*?(?:\\.gradle|build)/");

    /** A tree of which only the answers of Git are known. */
    public WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
            SortedMap<String, String> digests) {
        this(headCommit, dirty, changes, digests, new TreeMap<>(), new TreeSet<>());
    }

    /**
     * @param baseCommit  available commit, or {@code null} to compare with HEAD
     * @param sourceFiles the files of the source and resource directories, each with the SHA-256 of its bytes
     * @param excluded    files that the gate itself writes while it runs
     * @param gateFiles   files that do not make the working tree dirty
     */
    public static WorkingTree capture(GitRepository git, String baseCommit, SortedMap<String, String> sourceFiles,
            Predicate<String> excluded, Predicate<String> gateFiles) throws IOException {
        SortedMap<String, String> files = new TreeMap<>(sourceFiles);
        files.keySet().removeIf(excluded);
        GitRepository.State state;
        try {
            state = git.capture(baseCommit, files.keySet());
        } catch (GitRepository.UnreadableFile e) {
            throw new IOException(e.getMessage() + (e.untracked() ? advice(e.path()) : ""), e);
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
        return new WorkingTree(state.head(), dirty, List.copyOf(changes), digests, files, state.local());
    }

    /**
     * Adds what the source directories show to what Git reports. Git compares a file with a commit, after its own
     * conversions, and says nothing about a file that it ignores. A test reads bytes. So each file of the source
     * directories is compared with the bytes that it had when the baseline was recorded.
     *
     * <p>One difference is no change: a checkout on another system writes other line endings, and both the recorded
     * file and this one are what a checkout of the same content writes where they are.
     *
     * <p>Git calls a file added if the commit of the baseline does not have it. The baseline can still have had it,
     * as a file that Git ignored. Then it is the file of the baseline, changed or not, and no new one: a test in it
     * existed before.
     *
     * @param recorded   the files of the source directories at the baseline, each with its digest in the form in
     *                   which the baseline keeps it
     * @param byBytes    those of {@code recorded} that were not what a checkout writes; only equal bytes are the same
     * @param stored     converts the SHA-256 of a file to the form of {@code recorded}
     * @param checkedOut the SHA-256 of what a checkout of the baseline commit writes here for each of the given
     *                   paths that it can decide on
     */
    public WorkingTree comparedWith(Map<String, String> recorded, Set<String> byBytes, UnaryOperator<String> stored,
            Function<Collection<String>, Map<String, String>> checkedOut) {
        SortedMap<String, ChangedFile.Status> statuses = new TreeMap<>();
        changes.forEach(change -> statuses.put(change.path(), change.status()));
        Set<String> paths = new TreeSet<>(recorded.keySet());
        paths.addAll(sourceFiles.keySet());
        List<String> converted = new ArrayList<>();
        for (String path : paths) {
            String before = recorded.get(path);
            String now = sourceFiles.get(path);
            ChangedFile.Status reported = statuses.get(path);
            if (reported != null) {
                if (reported == ChangedFile.Status.ADDED && before != null && now != null) {
                    if (stored.apply(now).equals(before)) {
                        statuses.remove(path);
                    } else {
                        statuses.put(path, ChangedFile.Status.MODIFIED);
                    }
                }
            } else if (before == null) {
                statuses.put(path, ChangedFile.Status.ADDED);
            } else if (now == null) {
                statuses.put(path, ChangedFile.Status.DELETED);
            } else if (!stored.apply(now).equals(before)) {
                // Git reports no change, so the content is that of the commit after the conversions.
                if (byBytes.contains(path)) {
                    statuses.put(path, ChangedFile.Status.MODIFIED);
                } else {
                    converted.add(path);
                }
            }
        }
        if (!converted.isEmpty()) {
            Map<String, String> written = checkedOut.apply(converted);
            for (String path : converted) {
                if (!sourceFiles.get(path).equals(written.get(path))) {
                    statuses.put(path, ChangedFile.Status.MODIFIED);
                }
            }
        }
        List<ChangedFile> all = new ArrayList<>();
        statuses.forEach((path, status) -> all.add(new ChangedFile(path, status)));
        return new WorkingTree(headCommit, dirty, List.copyOf(all), digests, sourceFiles, localFiles);
    }

    /** One digest for the files of the source directories, as a receipt names them. */
    public static String sourceFilesDigest(SortedMap<String, String> sourceFiles) {
        return Digests.sha256(CanonicalJson.write(sourceFiles));
    }

    /** One digest for the whole change set. */
    public static String changeSetDigest(SortedMap<String, String> digests) {
        return Digests.sha256(CanonicalJson.write(digests));
    }

    /** An untracked file in the way is mostly output of the build. */
    private static String advice(String path) {
        Matcher output = BUILD_OUTPUT.matcher(path);
        return output.find() ? " Add " + output.group() + " to .gitignore."
                : " If a build writes it, add it to .gitignore.";
    }
}
