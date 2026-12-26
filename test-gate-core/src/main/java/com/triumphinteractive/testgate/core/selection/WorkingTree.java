package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.FileContent;
import com.triumphinteractive.testgate.core.graph.LineEnding;
import com.triumphinteractive.testgate.core.graph.SourcesDigest;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.function.Supplier;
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
 * @param sourceFiles every file of the source and resource directories with its content
 * @param localFiles  paths from either inventory that {@code headCommit} does not contain
 */
public record WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
        SortedMap<String, String> digests, SortedMap<String, FileContent> sourceFiles,
        SortedSet<String> localFiles) {

    private static final Pattern BUILD_OUTPUT = Pattern.compile("^(?:[^/]+/)*?(?:\\.gradle|build)/");

    /** A tree of which only the answers of Git are known. */
    public WorkingTree(String headCommit, boolean dirty, List<ChangedFile> changes,
            SortedMap<String, String> digests) {
        this(headCommit, dirty, changes, digests, new TreeMap<>(), new TreeSet<>());
    }

    /**
     * @param baseCommit  available commit, or {@code null} to compare with HEAD
     * @param sourceFiles the files of the source and resource directories, each with its content
     * @param excluded    files that the gate itself writes while it runs
     * @param gateFiles   files that do not make the working tree dirty
     */
    public static WorkingTree capture(GitRepository git, String baseCommit,
            SortedMap<String, FileContent> sourceFiles, Predicate<String> excluded, Predicate<String> gateFiles)
            throws IOException {
        return capture(git, baseCommit, sourceFiles, List.of(), excluded, gateFiles);
    }

    /** Ask about the paths of deleted resources in the same Git snapshot as the ones still on disk. */
    public static WorkingTree capture(GitRepository git, String baseCommit, SortedMap<String, FileContent> sourceFiles,
            Collection<String> recordedPaths, Predicate<String> excluded, Predicate<String> gateFiles) throws IOException {
        SortedMap<String, FileContent> files = new TreeMap<>(sourceFiles);
        files.keySet().removeIf(excluded);
        SortedSet<String> paths = new TreeSet<>(files.keySet());
        paths.addAll(recordedPaths);
        GitRepository.State state;
        try {
            state = git.capture(baseCommit, paths);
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
     * <p>One difference is no change: the same text with the other line ending, if both files are what a checkout
     * writes where they are. The baseline says so for its file by naming the ending, and Git says with which ending
     * it writes the file here. Whatever else Git does to a file on its way to the working tree is a change.
     *
     * <p>Git calls a file added if the commit of the baseline does not have it. The baseline can still have had it,
     * as a file that Git ignored. Then it is the file of the baseline, changed or not, and no new one: a test in it
     * existed before.
     *
     * @param recorded   the files of the source directories at the baseline, each as {@link FileContent#recorded}
     *                   names it
     * @param stored     converts the SHA-256 of a file to the form of {@code recorded}
     * @param deleted    true if a missing input was also removed from disk
     * @param checkedOut path to the line ending with which a checkout of the baseline commit writes the file here.
     *                   Asked only for a file that differs from the baseline in its line ending alone
     */
    public WorkingTree comparedWith(Map<String, String> recorded, UnaryOperator<String> stored,
            Predicate<String> deleted, Supplier<Map<String, LineEnding>> checkedOut) {
        SortedMap<String, ChangedFile.Status> statuses = new TreeMap<>();
        changes.forEach(change -> statuses.put(change.path(), change.status()));
        SortedSet<String> paths = new TreeSet<>(recorded.keySet());
        paths.addAll(sourceFiles.keySet());
        List<String> otherEnding = new ArrayList<>();
        for (String path : paths) {
            String before = recorded.get(path);
            FileContent now = sourceFiles.get(path);
            ChangedFile.Status reported = statuses.get(path);
            boolean sameBytes = before != null && now != null
                    && (before.equals(now.recorded(false, stored)) || before.equals(now.recorded(true, stored)));
            if (before != null && now == null && !deleted.test(path)) {
                // Even a file edited in Git can have left the build without being deleted.
                statuses.put(path, ChangedFile.Status.EXCLUDED);
            } else if (reported != null) {
                if (reported == ChangedFile.Status.ADDED && before != null && now != null) {
                    if (sameBytes) {
                        statuses.remove(path);
                    } else {
                        statuses.put(path, ChangedFile.Status.MODIFIED);
                    }
                }
            } else if (before == null) {
                statuses.put(path, ChangedFile.Status.ADDED);
            } else if (now == null) {
                statuses.put(path, ChangedFile.Status.DELETED);
            } else if (before.equals(now.recordedWithOtherEnding(stored))) {
                otherEnding.add(path);
            } else if (!sameBytes) {
                statuses.put(path, ChangedFile.Status.MODIFIED);
            }
        }
        if (!otherEnding.isEmpty()) {
            Map<String, LineEnding> written = checkedOut.get();
            for (String path : otherEnding) {
                if (sourceFiles.get(path).ending() != written.get(path)) {
                    statuses.put(path, ChangedFile.Status.MODIFIED);
                }
            }
        }
        List<ChangedFile> all = new ArrayList<>();
        statuses.forEach((path, status) -> all.add(new ChangedFile(path, status)));
        return new WorkingTree(headCommit, dirty, List.copyOf(all), digests, sourceFiles, localFiles);
    }

    /**
     * Whether the checked-out commit has the file, Git reports no change of it since the baseline, and
     * {@link #comparedWith} still found other bytes than in the baseline.
     */
    boolean hiddenFromGit(String path) {
        return changes.contains(new ChangedFile(path, ChangedFile.Status.MODIFIED)) && !digests.containsKey(path)
                && !localFiles.contains(path);
    }

    /**
     * One digest for the files of the source directories, of their paths and bytes.
     *
     * @param stored converts the SHA-256 of a file to the form in which a document may keep it
     */
    public String sourceFilesDigest(UnaryOperator<String> stored) {
        return SourcesDigest.of(SourcesDigest.digests(sourceFiles, stored));
    }

    /** The files that the checked-out commit does not contain, each with the digest of its bytes. */
    public SortedMap<String, String> localFileDigests(UnaryOperator<String> stored) {
        SortedMap<String, String> local = SourcesDigest.digests(sourceFiles, stored);
        local.keySet().retainAll(localFiles);
        return local;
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
