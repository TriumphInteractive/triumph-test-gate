package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * State of the checkout at one moment.
 *
 * @param headCommit checked-out commit
 * @param dirty      the files on disk differ from {@code headCommit}
 * @param changes    differences from the baseline commit, or from {@code headCommit} without a baseline
 * @param digests    path of each change to the SHA-256 of its content, {@code null} for a deleted file
 */
public record WorkingTree(
        String headCommit, boolean dirty, List<ChangedFile> changes, SortedMap<String, String> digests) {

    private static final Pattern BUILD_OUTPUT = Pattern.compile("^(?:[^/]+/)*?(?:\\.gradle|build)/");

    /**
     * @param baseCommit available commit, or {@code null} to compare with HEAD
     * @param sourceDirs repository-relative source and resource directories
     * @param excluded   files that the gate itself writes while it runs
     * @param gateFiles  files that do not make the working tree dirty
     */
    public static WorkingTree capture(Path root, GitRepository git, String baseCommit, Collection<String> sourceDirs,
            Predicate<String> excluded, Predicate<String> gateFiles) throws IOException {
        String head = git.head();
        GitRepository.Listing listing = git.listFiles(sourceDirs);
        List<ChangedFile> uncommitted = git.changes(head, listing);
        List<ChangedFile> all = baseCommit == null || baseCommit.equals(head)
                ? uncommitted : git.changes(baseCommit, listing);
        List<ChangedFile> changes = all.stream().filter(change -> !excluded.test(change.path())).toList();
        boolean dirty = uncommitted.stream().anyMatch(change -> change.status() != ChangedFile.Status.GIT_IGNORED
                && !excluded.test(change.path()) && !gateFiles.test(change.path()));
        SortedMap<String, String> digests = new TreeMap<>();
        for (ChangedFile change : changes) {
            try {
                digests.put(change.path(), digest(root, change));
            } catch (IOException e) {
                String advice = listing.untracked().contains(change.path()) ? advice(change.path(), sourceDirs) : "";
                throw new IOException(e.getMessage() + advice, e);
            }
        }
        return new WorkingTree(head, dirty, changes, digests);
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

    private static String digest(Path root, ChangedFile change) throws IOException {
        if (change.status() == ChangedFile.Status.DELETED) {
            return null;
        }
        Path file = root.resolve(change.path());
        if (Files.isSymbolicLink(file)) {
            return Digests.sha256("link " + Files.readSymbolicLink(file));
        }
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                ? Digests.sha256(file) : Digests.sha256("directory");
    }
}
