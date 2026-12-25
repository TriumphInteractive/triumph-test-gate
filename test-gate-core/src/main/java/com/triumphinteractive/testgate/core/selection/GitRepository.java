package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Read-only access to a repository through the {@code git} executable.
 *
 * <p>Differences are found with a temporary index that is filled from the commit. The index of the user is not
 * trusted, because its flags {@code assume-unchanged} and {@code skip-worktree} hide edits.
 */
public final class GitRepository {

    /** What {@link ConfigurationException} names instead of an option of the build. */
    private static final String REPOSITORY = "repository";
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final List<String> SETTINGS = List.of(
            "core.quotepath=false", "core.fsmonitor=false", "core.untrackedCache=false", "core.sparseCheckout=false",
            "core.splitIndex=false", "core.safecrlf=false", "core.hooksPath=/dev/null", "diff.autoRefreshIndex=true");

    private static final String GITLINK_MODE = "160000";
    private static final int ATTEMPTS = 3;

    private static final Executor THREADS = call -> Thread.ofPlatform().daemon().name("test-gate-git").start(call);

    private final Path root;
    private final Queue<CompletableFuture<?>> calls = new ConcurrentLinkedQueue<>();

    private GitRepository(Path root) {
        this.root = root;
    }

    /** @param root top level of the working tree */
    public static GitRepository open(Path root) {
        GitRepository git = new GitRepository(root);
        Result found = git.run(Map.of(), null, "rev-parse", "--is-inside-work-tree", "--show-prefix");
        List<String> answers = git.text(found.output()).lines().toList();
        if (found.exitCode() != 0 || answers.isEmpty() || !answers.getFirst().equals("true")) {
            throw new ConfigurationException(REPOSITORY, root + " is not in a Git working tree. The gate compares the "
                    + "files with a commit, so a bare repository or its .git directory is not enough. Git said: "
                    + (found.error().isEmpty() ? "not inside a work tree" : found.error()));
        }
        if (answers.size() > 1 && !answers.get(1).isBlank()) {
            throw new GitException(root + " is not the top level of a Git working tree");
        }
        return git;
    }

    public String head() {
        Result head = run(Map.of(), null, "rev-parse", "--verify", "--end-of-options", "HEAD^{commit}");
        if (head.exitCode() != 0) {
            throw new ConfigurationException(REPOSITORY, root + " has no commit that is checked out. The gate compares "
                    + "the files with a commit, so a new repository needs its first commit. Git said: " + head.error());
        }
        return text(head.output()).strip();
    }

    /** False for a commit that a shallow clone does not have. */
    public boolean hasCommit(String commit) {
        return COMMIT.matcher(commit).matches()
                && run(Map.of(), null, "cat-file", "-e", commit + "^{commit}").exitCode() == 0;
    }

    /** Content of a file in a commit, without any conversion; empty if the commit does not have it. */
    public Optional<byte[]> content(String commit, String path) {
        Result result = run(Map.of(), null, "cat-file", "blob", requireCommit(commit) + ":" + path);
        if (result.exitCode() == 0) {
            return Optional.of(result.output());
        }
        String listed = text(run(Map.of(), null, "ls-tree", "-z", "--full-tree", "--name-only", commit, "--", path)
                .checked());
        if (listed.isEmpty()) {
            return Optional.empty();
        }
        throw new GitException("Cannot read " + path + " at " + commit + ": " + result.error());
    }

    /**
     * Everything that differs between a commit and the files on disk, sorted by path.
     *
     * @param sourceDirs repository-relative source and resource directories. Files in them take part in the build even
     *                   if Git ignores them, so ignored ones are reported, unless the whole directory is ignored
     *                   (generated sources)
     */
    public List<ChangedFile> changes(String commit, Collection<String> sourceDirs) {
        return consistently(() -> capture(commit, sourceDirs, null)).files();
    }

    /** One comparison with one commit. @param head the checked-out commit to watch, or {@code null} */
    private Changes capture(String commit, Collection<String> sourceDirs, String head) {
        CompletableFuture<Listing> files = listFiles(sourceDirs);
        Scan scan = null;
        try {
            scan = new Scan(commit, files, sourceDirs, new ConcurrentHashMap<>());
            confirm(join(files), head, List.of(scan));
            return scan.changes;
        } finally {
            // No process may still read the index when it is deleted.
            settle();
            if (scan != null) {
                scan.close();
            }
        }
    }

    /**
     * The checked-out commit with what differs from it, and what differs from {@code baseCommit}. The two comparisons
     * run side by side.
     *
     * @param baseCommit {@code null} to compare with the checked-out commit only
     */
    Comparison compare(String baseCommit, Collection<String> sourceDirs) {
        return consistently(() -> {
            CompletableFuture<Listing> files = listFiles(sourceDirs);
            // The state of a repository inside this one does not depend on the commit that this one is compared with.
            Map<String, Nested> nested = new ConcurrentHashMap<>();
            CompletableFuture<Scan> sinceBase = baseCommit == null ? null
                    : start(() -> new Scan(baseCommit, files, sourceDirs, nested));
            String head = head();
            Scan own = null;
            Scan base = null;
            try {
                own = head.equals(baseCommit) ? null : new Scan(head, files, sourceDirs, nested);
                base = sinceBase == null ? null : join(sinceBase);
                List<Scan> scans = Stream.of(own, base).filter(Objects::nonNull).toList();
                confirm(join(files), head, scans);
                Changes uncommitted = (own == null ? base : own).changes;
                Changes since = (base == null ? own : base).changes;
                return new Comparison(head, uncommitted.files(), since.files(), since.nested(), join(files));
            } finally {
                // No process may still read an index when it is deleted.
                settle();
                Stream.of(own, base).filter(Objects::nonNull).forEach(Scan::close);
                if (sinceBase != null && base == null) {
                    sinceBase.thenAccept(Scan::close);
                }
            }
        });
    }

    /**
     * Files can change while they are compared, and the parts of a comparison would then describe a tree that never
     * existed: a listing from before an edit and differences from after it. A capture counts only if a second look at
     * its end finds the same names, the same differences, and the same commit. Not seen: an edit that keeps size and
     * time of a file after its content was read, and whatever happens after the second look.
     */
    private <T> T consistently(Supplier<T> capture) {
        try {
            for (int attempt = 1;; attempt++) {
                try {
                    return capture.get();
                } catch (ChangedWhileReading e) {
                    settle();
                    if (attempt == ATTEMPTS) {
                        throw new GitException("The files of " + root + " changed while the gate compared them with a "
                                + "commit, " + ATTEMPTS + " times in a row (" + e.getMessage() + "). Run it again when "
                                + "nothing else writes to the working tree.");
                    }
                }
            }
        } finally {
            settle();
        }
    }

    /**
     * The second look. It lists the same source directories as the first: a rule that begins to ignore one of them is
     * a changed file itself.
     *
     * @param head the commit that was checked out at the start, or {@code null} to skip it
     */
    private void confirm(Listing first, String head, List<Scan> scans) {
        CompletableFuture<Listing> again = listFiles(first::visibleDirs);
        CompletableFuture<String> headAgain = head == null ? null : start(this::head);
        List<CompletableFuture<Boolean>> same = scans.stream().map(scan -> start(scan::isUnchanged)).toList();
        if (!join(again).equals(first)) {
            throw new ChangedWhileReading("the list of files");
        }
        if (headAgain != null && !join(headAgain).equals(head)) {
            throw new ChangedWhileReading("the commit that is checked out");
        }
        for (int i = 0; i < scans.size(); i++) {
            if (!join(same.get(i))) {
                throw new ChangedWhileReading("the differences from " + scans.get(i).commit);
            }
        }
    }

    /**
     * Starts to list the names of the files on disk. They do not depend on a commit, so one listing serves several
     * comparisons.
     */
    private CompletableFuture<Listing> listFiles(Collection<String> sourceDirs) {
        return listFiles(() -> withoutIgnored(sourceDirs));
    }

    /** @param visibleDirs gives the source directories that Git does not ignore as a whole */
    private CompletableFuture<Listing> listFiles(Supplier<List<String>> visibleDirs) {
        CompletableFuture<Set<String>> tracked = start(() -> names(run(Map.of(), null, "ls-files", "-z").checked()));
        CompletableFuture<Set<String>> untracked = start(
                () -> names(run(Map.of(), null, "ls-files", "-z", "--others", "--exclude-standard").checked()));
        return start(() -> {
            List<String> dirs = visibleDirs.get();
            Set<String> inSources = Set.of();
            if (!dirs.isEmpty()) {
                List<String> command = new ArrayList<>(List.of("ls-files", "-z", "--others", "--"));
                command.addAll(dirs);
                inSources = names(run(Map.of(), null, command.toArray(String[]::new)).checked());
            }
            return new Listing(join(tracked), join(untracked), inSources, dirs);
        });
    }

    /** Runs next to the caller. Git waits for its pipes, so each call has a thread of its own. */
    private <T> CompletableFuture<T> start(Supplier<T> call) {
        CompletableFuture<T> started = CompletableFuture.supplyAsync(call, THREADS);
        calls.add(started);
        return started;
    }

    /** The result, or the failure as the call threw it. */
    private static <T> T join(CompletableFuture<T> call) {
        try {
            return call.join();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }

    /** Waits for every call that was started. After a failure, no process may still use the directory. */
    private void settle() {
        for (CompletableFuture<?> call = calls.poll(); call != null; call = calls.poll()) {
            call.handle((result, failure) -> null).join();
        }
    }

    /** One comparison with a commit. It keeps its index until it is closed, for the second look. */
    private final class Scan {

        private final String commit;
        private final Path scratch;
        private final Map<String, String> index;
        private final List<String> differences;
        private final Changes changes;

        Scan(String commit, CompletableFuture<Listing> files, Collection<String> sourceDirs,
                Map<String, Nested> nested) {
            this.commit = requireCommit(commit);
            try {
                scratch = Files.createTempDirectory("test-gate-git");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            index = Map.of("GIT_INDEX_FILE", scratch.resolve("index").toString());
            try {
                // From the commit and not from the index, which the next commands write.
                CompletableFuture<List<String>> tree = start(() -> split(
                        run(Map.of(), null, "ls-tree", "-r", "-z", "--full-tree", commit).checked()));
                run(index, null, "read-tree", commit).checked();
                // A new index knows no file, and the comparison would read each one twice: to compare it, and to note
                // that it is the same. Noting it first leaves one read.
                run(index, null, "update-index", "-q", "--refresh").checked();
                differences = differences();
                changes = changes(join(tree), join(files), sourceDirs, nested);
            } catch (RuntimeException e) {
                close();
                throw e;
            }
        }

        /** Without submodules: Git asks the index of each, whose flags can hide edits. We look into them ourselves. */
        private List<String> differences() {
            return split(run(index, null, "diff", "--name-status", "-z", "--no-renames", "--no-ext-diff",
                    "--no-textconv", "--no-color", "--no-relative", "--ignore-submodules=all").checked());
        }

        boolean isUnchanged() {
            return differences().equals(differences);
        }

        private Changes changes(List<String> tree, Listing listing, Collection<String> sourceDirs,
                Map<String, Nested> nested) {
            Set<String> before = new TreeSet<>();
            Map<String, String> links = new TreeMap<>();
            for (String entry : tree) {
                // <mode> <type> <object>, a tab, and the path
                int tab = entry.indexOf('\t');
                String path = entry.substring(tab + 1);
                before.add(path);
                if (entry.startsWith(GITLINK_MODE + " ")) {
                    links.put(path, entry.substring(0, tab).substring(entry.lastIndexOf(' ', tab) + 1));
                }
            }
            TreeMap<String, Status> changes = new TreeMap<>();
            for (int i = 0; i < differences.size(); i += 2) {
                changes.put(differences.get(i + 1), differences.get(i).equals("D") ? Status.DELETED : Status.MODIFIED);
            }
            add(changes, listing.tracked(), before, Status.ADDED);
            add(changes, listing.untracked(), before, Status.ADDED);
            add(changes, listing.inSources(), before, Status.GIT_IGNORED);
            addCaseOnlyRenames(changes, before, listing.tracked());
            Map<String, String> states = addRepositories(changes, links, sourceDirs, nested);
            return new Changes(changes.entrySet().stream()
                    .map(entry -> new ChangedFile(entry.getKey(), entry.getValue())).toList(), states);
        }

        void close() {
            deleteScratch(scratch);
        }
    }

    /**
     * Decides about submodules and other repositories inside this one. Such a directory is no change only if it is a
     * submodule whose files are exactly those of the commit that this repository records for it. One that is not
     * checked out does not have these files, so it counts as deleted. Git lists a repository that it does not track
     * with a slash at the end.
     *
     * @param links  submodules of the compared commit with the commit that it records for each
     * @param nested what is known about the repositories by path
     * @return state digest of each repository that is a change
     */
    private Map<String, String> addRepositories(TreeMap<String, Status> changes, Map<String, String> links,
            Collection<String> sourceDirs, Map<String, Nested> nested) {
        for (String path : List.copyOf(changes.keySet())) {
            if (path.endsWith("/")) {
                changes.put(path.substring(0, path.length() - 1), changes.remove(path));
            }
        }
        Set<String> candidates = new TreeSet<>(links.keySet());
        changes.forEach((path, status) -> {
            if (status != Status.DELETED) {
                candidates.add(path);
            }
        });
        Map<String, String> states = new TreeMap<>();
        for (String path : candidates) {
            Path directory = root.resolve(path);
            String recorded = links.get(path);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                if (recorded != null) {
                    changes.put(path, Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                            ? Status.MODIFIED : Status.DELETED);
                }
            } else if (Files.exists(directory.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                Nested state = nested.computeIfAbsent(path, repository -> nestedState(repository, sourceDirs));
                if (recorded != null && recorded.equals(state.cleanAt())) {
                    changes.remove(path);
                } else {
                    changes.put(path, recorded == null ? Status.ADDED : Status.MODIFIED);
                    states.put(path, state.digest());
                }
            } else if (recorded != null) {
                changes.put(path, Status.DELETED);
            }
        }
        return states;
    }

    /**
     * Compares the repository in a directory with its own checked-out commit, with an index of our own as for this
     * one, and recursively. A repository that cannot be read (no commit yet, damaged) fails the command with what Git
     * says about it. Source directories inside of it count there as they do here: a file in them that Git ignores is
     * a change.
     */
    private Nested nestedState(String path, Collection<String> sourceDirs) {
        Path directory = root.resolve(path);
        GitRepository inner = open(directory);
        String head = inner.head();
        List<String> innerDirs = sourceDirs.stream().filter(dir -> dir.startsWith(path + "/"))
                .map(dir -> dir.substring(path.length() + 1)).toList();
        Changes changes = inner.consistently(() -> inner.capture(head, innerDirs, head));
        Map<String, Object> state = new TreeMap<>();
        state.put("commit", head);
        try {
            for (ChangedFile change : changes.files()) {
                String repository = changes.nested().get(change.path());
                state.put("file " + change.path(), repository != null ? repository
                        : String.valueOf(WorkingTree.digest(directory, change)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Nested(changes.files().isEmpty() ? head : null, Digests.sha256(CanonicalJson.write(state)));
    }

    private void add(Map<String, Status> changes, Set<String> present, Set<String> before, Status status) {
        for (String path : present) {
            if (!before.contains(path) && Files.exists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
                changes.putIfAbsent(path, status);
            }
        }
    }

    /** On a case-insensitive file system the old name still opens the renamed file. */
    private static void addCaseOnlyRenames(Map<String, Status> changes, Set<String> before, Set<String> tracked) {
        Set<String> added = new HashSet<>();
        changes.forEach((path, status) -> {
            if (status == Status.ADDED) {
                added.add(path.toLowerCase(Locale.ROOT));
            }
        });
        for (String path : before) {
            if (!tracked.contains(path) && added.contains(path.toLowerCase(Locale.ROOT))) {
                changes.put(path, Status.DELETED);
            }
        }
    }

    private List<String> withoutIgnored(Collection<String> dirs) {
        List<String> candidates = dirs.stream().distinct().sorted().toList();
        if (candidates.isEmpty()) {
            return candidates;
        }
        byte[] input = (String.join("\0", candidates) + "\0").getBytes(StandardCharsets.UTF_8);
        Result result = run(Map.of(), input, "check-ignore", "-z", "--stdin", "--no-index");
        if (result.exitCode() != 0 && result.exitCode() != 1) {
            result.checked();
        }
        Set<String> ignored = names(result.output());
        return candidates.stream().filter(dir -> !ignored.contains(dir)).toList();
    }

    private static String requireCommit(String commit) {
        if (!COMMIT.matcher(commit).matches()) {
            throw new GitException("Not a full commit id: " + commit);
        }
        return commit;
    }

    private Set<String> names(byte[] output) {
        return new TreeSet<>(split(output));
    }

    private List<String> split(byte[] output) {
        String text = text(output);
        return text.isEmpty() ? List.of() : List.of(text.substring(0, text.length() - 1).split("\0", -1));
    }

    private String text(byte[] output) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output)).toString();
        } catch (CharacterCodingException e) {
            throw new GitException("The repository has a file name that is not valid UTF-8");
        }
    }

    private Result run(Map<String, String> environment, byte[] input, String... arguments) {
        List<String> command = new ArrayList<>(List.of("git", "--no-pager"));
        if (!arguments[0].equals("check-ignore")) {
            command.add("--literal-pathspecs");
        }
        for (String setting : SETTINGS) {
            command.add("-c");
            command.add(setting);
        }
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile());
        builder.environment().keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        builder.environment().putAll(Map.of("GIT_OPTIONAL_LOCKS", "0", "GIT_TERMINAL_PROMPT", "0",
                "GIT_NO_REPLACE_OBJECTS", "1", "LC_ALL", "C"));
        builder.environment().putAll(environment);
        try {
            Process process = builder.start();
            CompletableFuture<byte[]> error = start(() -> readAll(process.getErrorStream()));
            try (OutputStream stdin = process.getOutputStream()) {
                if (input != null) {
                    stdin.write(input);
                }
            }
            byte[] output = readAll(process.getInputStream());
            int exitCode = process.waitFor();
            return new Result(arguments[0], exitCode, output,
                    new String(join(error), StandardCharsets.UTF_8).strip());
        } catch (IOException e) {
            throw new ConfigurationException(REPOSITORY, "Cannot run git, which the gate needs on the PATH: "
                    + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitException("Interrupted while git was running");
        }
    }

    private static byte[] readAll(InputStream stream) {
        try (stream) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteScratch(Path scratch) {
        if (scratch == null) {
            return;
        }
        try (var files = Files.list(scratch)) {
            for (Path file : files.toList()) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(scratch);
        } catch (IOException e) {
            scratch.toFile().deleteOnExit();
        }
    }

    /**
     * @param uncommitted differences from {@code head}
     * @param sinceBase   differences from the base commit, or {@code uncommitted} without one
     */
    record Comparison(String head, List<ChangedFile> uncommitted, List<ChangedFile> sinceBase,
            Map<String, String> nestedSinceBase, Listing listing) {
    }

    /** @param nested state digest of each changed path that is a repository of its own */
    private record Changes(List<ChangedFile> files, Map<String, String> nested) {
    }

    /**
     * @param cleanAt the checked-out commit if the files are exactly those of it, else {@code null}
     * @param digest  stands for the commit and the content of every file that differs from it
     */
    private record Nested(String cleanAt, String digest) {
    }

    /** The second look at the end of a capture found something else than the first. */
    private static final class ChangedWhileReading extends RuntimeException {

        private static final long serialVersionUID = 1L;

        ChangedWhileReading(String what) {
            super(what + " changed");
        }
    }

    /**
     * @param inSources   untracked files below source directories, whether Git ignores them or not
     * @param visibleDirs the source directories that were listed for it
     */
    record Listing(Set<String> tracked, Set<String> untracked, Set<String> inSources, List<String> visibleDirs) {
    }

    private record Result(String command, int exitCode, byte[] output, String error) {

        byte[] checked() {
            if (exitCode != 0) {
                throw new GitException("git " + command + " failed with exit code " + exitCode + ": " + error);
            }
            return output;
        }
    }
}
