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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.SortedMap;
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
    /** As a source directory. */
    private static final String WHOLE_REPOSITORY = "";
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
     * The state of the working tree and of the repositories inside it at one moment.
     *
     * <p>Git answers at slightly different times: the names of the files, the differences from each commit, the
     * checked-out commit, and the same again for every repository inside. Put together, the answers could describe a
     * tree that never existed, for example a listing from before an edit and differences from after it. So the whole
     * tree is looked at twice, and the result counts only if both looks found the same, down to the content of every
     * file that differs. Otherwise the later look is compared with one more. Not seen: an edit of a file that equals
     * its commit which keeps size and time, and whatever happens after the last look.
     *
     * @param baseCommit {@code null} to compare with the checked-out commit only
     * @param sourceDirs repository-relative source and resource directories. Files in them take part in the build
     *                   even if Git ignores them, so the ignored ones are listed with their content, unless the whole
     *                   directory is ignored (generated sources). The empty path stands for the whole repository
     * @throws UnreadableFile if a file that differs cannot be read
     */
    public State capture(String baseCommit, Collection<String> sourceDirs) throws IOException {
        try (Capture capture = new Capture()) {
            State last = look(baseCommit, sourceDirs, capture);
            for (int attempt = 1;; attempt++) {
                State again = look(baseCommit, sourceDirs, capture);
                if (again.equals(last)) {
                    return again;
                }
                if (attempt == ATTEMPTS) {
                    throw new GitException("The files of " + root + " changed while the gate compared them with a "
                            + "commit, " + ATTEMPTS + " times in a row (" + last.differenceFrom(again) + " changed). "
                            + "Run it again when nothing else writes to the working tree.");
                }
                last = again;
            }
        }
    }

    /** One look at this repository and at those inside it. It leaves no process behind. */
    private State look(String baseCommit, Collection<String> sourceDirs, Capture capture) throws IOException {
        try {
            CompletableFuture<Listing> listing = listFiles(sourceDirs, capture);
            String head = head();
            // The two comparisons run side by side.
            CompletableFuture<Differences> base = baseCommit == null || baseCommit.equals(head) ? null
                    : start(() -> capture.index(this, baseCommit).differences());
            Differences own = capture.index(this, head).differences();
            Assembly assembly = new Assembly(join(listing), sourceDirs, capture);
            SortedMap<String, Change> uncommitted = assembly.changes(own);
            SortedMap<String, Change> sinceBase = base == null ? uncommitted : assembly.changes(join(base));
            return new State(head, uncommitted, sinceBase, assembly.ignored);
        } finally {
            // No process may still read an index when it is deleted.
            settle();
        }
    }

    /** Starts to list the names of the files on disk. They do not depend on a commit. */
    private CompletableFuture<Listing> listFiles(Collection<String> sourceDirs, Capture capture) {
        CompletableFuture<Set<String>> tracked = start(() -> names(run(Map.of(), null, "ls-files", "-z").checked()));
        CompletableFuture<Set<String>> untracked = start(
                () -> names(run(Map.of(), null, "ls-files", "-z", "--others", "--exclude-standard").checked()));
        return start(() -> {
            // The same directories for every look: a rule that begins to ignore one of them is a changed file itself.
            List<String> dirs = capture.visibleDirs.computeIfAbsent(root, unused -> withoutIgnored(sourceDirs));
            Set<String> ignored = Set.of();
            if (!dirs.isEmpty()) {
                List<String> command = new ArrayList<>(
                        List.of("ls-files", "-z", "--others", "--ignored", "--exclude-standard", "--"));
                if (!dirs.contains(WHOLE_REPOSITORY)) {
                    command.addAll(dirs);
                }
                ignored = names(run(Map.of(), null, command.toArray(String[]::new)).checked());
            }
            return new Listing(join(tracked), join(untracked), ignored);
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

    /**
     * What one capture keeps between its looks: the scratch indexes of this repository and of those inside it, so that
     * a later look reads only the files that changed since the one before.
     */
    private static final class Capture implements AutoCloseable {

        private final Map<String, Index> indexes = new ConcurrentHashMap<>();
        private final Map<Path, List<String>> visibleDirs = new ConcurrentHashMap<>();

        Index index(GitRepository repository, String commit) {
            return indexes.computeIfAbsent(repository.root + "\n" + commit, unused -> repository.new Index(commit));
        }

        @Override
        public void close() {
            indexes.values().forEach(Index::delete);
        }
    }

    /**
     * An index of our own, filled from a commit. The index of the user is not used: its flags hide edits, and its
     * sizes and times would let an edit pass that keeps both.
     */
    private final class Index {

        private final Path scratch;
        private final Map<String, String> environment;
        private final List<String> tree;

        Index(String commit) {
            requireCommit(commit);
            try {
                scratch = Files.createTempDirectory("test-gate-git");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            environment = Map.of("GIT_INDEX_FILE", scratch.resolve("index").toString());
            // From the commit and not from the index, which the next commands write.
            CompletableFuture<List<String>> listed = start(
                    () -> split(run(Map.of(), null, "ls-tree", "-r", "-z", "--full-tree", commit).checked()));
            try {
                run(environment, null, "read-tree", commit).checked();
                // A new index knows no file, and the comparison would read each one twice: to compare it, and to note
                // that it is the same. Noting it first leaves one read.
                run(environment, null, "update-index", "-q", "--refresh").checked();
                tree = join(listed);
            } catch (RuntimeException e) {
                listed.handle((result, failure) -> null).join();
                delete();
                throw e;
            }
        }

        /** Without submodules: Git asks the index of each, whose flags can hide edits. We look into them ourselves. */
        Differences differences() {
            return new Differences(tree, split(run(environment, null, "diff", "--name-status", "-z", "--no-renames",
                    "--no-ext-diff", "--no-textconv", "--no-color", "--no-relative", "--ignore-submodules=all")
                    .checked()));
        }

        void delete() {
            try (var files = Files.list(scratch)) {
                for (Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
                Files.deleteIfExists(scratch);
            } catch (IOException e) {
                scratch.toFile().deleteOnExit();
            }
        }
    }

    /**
     * Puts the answers of Git for one look together, and reads the content of what differs. A repository inside this
     * one is looked at once, whatever commits this one is compared with.
     */
    private final class Assembly {

        private final Listing listing;
        private final Collection<String> sourceDirs;
        private final Capture capture;
        private final Map<String, Nested> nested = new HashMap<>();
        private final Map<String, String> digests = new HashMap<>();
        private final SortedMap<String, String> ignored = new TreeMap<>();

        Assembly(Listing listing, Collection<String> sourceDirs, Capture capture) throws IOException {
            this.listing = listing;
            this.sourceDirs = sourceDirs;
            this.capture = capture;
            for (String path : listing.ignored()) {
                if (path.endsWith("/")) {
                    // Git lists a repository that it does not track with a slash at the end.
                    String repository = path.substring(0, path.length() - 1);
                    ignored.put(repository, nested(repository).digest());
                } else if (Files.exists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
                    ignored.put(path, digest(path));
                }
            }
        }

        SortedMap<String, Change> changes(Differences found) throws IOException {
            Set<String> before = new TreeSet<>();
            Map<String, String> links = new TreeMap<>();
            for (String entry : found.tree()) {
                // <mode> <type> <object>, a tab, and the path
                int tab = entry.indexOf('\t');
                String path = entry.substring(tab + 1);
                before.add(path);
                if (entry.startsWith(GITLINK_MODE + " ")) {
                    links.put(path, entry.substring(0, tab).substring(entry.lastIndexOf(' ', tab) + 1));
                }
            }
            TreeMap<String, Status> statuses = new TreeMap<>();
            for (int i = 0; i < found.diff().size(); i += 2) {
                statuses.put(found.diff().get(i + 1),
                        found.diff().get(i).equals("D") ? Status.DELETED : Status.MODIFIED);
            }
            add(statuses, listing.tracked(), before, Status.ADDED);
            add(statuses, listing.untracked(), before, Status.ADDED);
            addCaseOnlyRenames(statuses, before, listing.tracked());
            Map<String, String> states = addRepositories(statuses, links);
            SortedMap<String, Change> changes = new TreeMap<>();
            for (Map.Entry<String, Status> entry : statuses.entrySet()) {
                String path = entry.getKey();
                Status status = entry.getValue();
                changes.put(path, new Change(status, states.containsKey(path) ? states.get(path)
                        : status == Status.DELETED ? null : digest(path)));
            }
            return changes;
        }

        /**
         * Decides about submodules and other repositories inside this one. Such a directory is no change only if it is
         * a submodule whose files are exactly those of the commit that this repository records for it. One that is not
         * checked out does not have these files, so it counts as deleted.
         *
         * @param links submodules of the compared commit with the commit that it records for each
         * @return state digest of each directory that is a change
         */
        private Map<String, String> addRepositories(TreeMap<String, Status> statuses, Map<String, String> links)
                throws IOException {
            for (String path : List.copyOf(statuses.keySet())) {
                if (path.endsWith("/")) {
                    statuses.put(path.substring(0, path.length() - 1), statuses.remove(path));
                }
            }
            Set<String> candidates = new TreeSet<>(links.keySet());
            statuses.forEach((path, status) -> {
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
                        statuses.put(path, Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                                ? Status.MODIFIED : Status.DELETED);
                    }
                } else if (Files.exists(directory.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                    Nested state = nested(path);
                    if (recorded != null && recorded.equals(state.cleanAt())) {
                        statuses.remove(path);
                    } else {
                        statuses.put(path, recorded == null ? Status.ADDED : Status.MODIFIED);
                        states.put(path, state.digest());
                    }
                } else if (recorded != null) {
                    // Files without a repository say nothing about a commit, so their content is the state.
                    String files = filesDigest(directory);
                    statuses.put(path, files == null ? Status.DELETED : Status.MODIFIED);
                    if (files != null) {
                        states.put(path, files);
                    }
                }
            }
            return states;
        }

        /**
         * Looks at the repository in a directory as at this one, compared with the commit that is checked out in it,
         * and so on for repositories inside of it. One that cannot be read (no commit yet, damaged) fails the command
         * with what Git says about it. The files that it ignores in the source directories join those of this one.
         */
        private Nested nested(String path) throws IOException {
            Nested known = nested.get(path);
            if (known == null) {
                State state = open(root.resolve(path)).look(null, inside(path, sourceDirs), capture);
                Map<String, Object> content = new TreeMap<>();
                content.put("commit", state.head());
                state.uncommitted().forEach((file, change) -> content.put("file " + file,
                        String.valueOf(change.digest())));
                state.ignored().forEach((file, digest) -> ignored.put(path + "/" + file, digest));
                known = new Nested(state.uncommitted().isEmpty() ? state.head() : null,
                        Digests.sha256(CanonicalJson.write(content)));
                nested.put(path, known);
            }
            return known;
        }

        private String digest(String path) throws IOException {
            String known = digests.get(path);
            if (known == null) {
                try {
                    known = contentDigest(root.resolve(path));
                } catch (IOException e) {
                    throw new UnreadableFile(path, listing.untracked().contains(path), e);
                }
                digests.put(path, known);
            }
            return known;
        }
    }

    /**
     * The source directories as a repository in {@code path} sees them. One that is the repository or contains it
     * makes the whole repository a source directory.
     */
    static List<String> inside(String path, Collection<String> sourceDirs) {
        List<String> inner = new ArrayList<>();
        for (String dir : sourceDirs) {
            if (dir.equals(WHOLE_REPOSITORY) || dir.equals(path) || path.startsWith(dir + "/")) {
                return List.of(WHOLE_REPOSITORY);
            }
            if (dir.startsWith(path + "/")) {
                inner.add(dir.substring(path.length() + 1));
            }
        }
        return inner;
    }

    private static String contentDigest(Path file) throws IOException {
        if (Files.isSymbolicLink(file)) {
            return Digests.sha256("link " + Files.readSymbolicLink(file));
        }
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                ? Digests.sha256(file) : Digests.sha256("directory");
    }

    /** One digest for the files below a directory, by their paths; {@code null} if there is none. */
    private static String filesDigest(Path directory) throws IOException {
        Map<String, Object> content = new TreeMap<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(file -> !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)).toList()) {
                content.put("file " + directory.relativize(file).toString().replace('\\', '/'), contentDigest(file));
            }
        }
        return content.isEmpty() ? null : Digests.sha256(CanonicalJson.write(content));
    }

    private void add(Map<String, Status> statuses, Set<String> present, Set<String> before, Status status) {
        for (String path : present) {
            if (!before.contains(path) && Files.exists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
                statuses.putIfAbsent(path, status);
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

    /** The source directories that Git does not ignore as a whole. */
    private List<String> withoutIgnored(Collection<String> dirs) {
        if (dirs.contains(WHOLE_REPOSITORY)) {
            return List.of(WHOLE_REPOSITORY);
        }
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

    /**
     * @param head        the commit that is checked out
     * @param uncommitted what differs from {@code head}, by path
     * @param sinceBase   what differs from the base commit, or {@code uncommitted} without one
     * @param ignored     the files that Git ignores in the source directories, also of the repositories inside this
     *                    one, each with the SHA-256 of its content
     */
    public record State(String head, SortedMap<String, Change> uncommitted, SortedMap<String, Change> sinceBase,
            SortedMap<String, String> ignored) {

        /** Names the first thing that another look found different. */
        private String differenceFrom(State other) {
            if (!head.equals(other.head)) {
                return "the commit that is checked out";
            }
            return firstDifference(uncommitted, other.uncommitted)
                    .or(() -> firstDifference(sinceBase, other.sinceBase))
                    .or(() -> firstDifference(ignored, other.ignored))
                    .orElse("nothing");
        }

        private static Optional<String> firstDifference(Map<String, ?> one, Map<String, ?> other) {
            Set<String> paths = new TreeSet<>(one.keySet());
            paths.addAll(other.keySet());
            return paths.stream().filter(path -> !one.containsKey(path) || !one.get(path).equals(other.get(path)))
                    .findFirst();
        }
    }

    /**
     * @param digest SHA-256 of the content, {@code null} for a deleted file. For a repository inside this one, it
     *               stands for the checked-out commit and the content of every file that differs from it
     */
    public record Change(Status status, String digest) {
    }

    /** A file that differs from the commit and cannot be read. */
    public static final class UnreadableFile extends IOException {

        private static final long serialVersionUID = 1L;

        private final String path;
        private final boolean untracked;

        UnreadableFile(String path, boolean untracked, IOException cause) {
            super(cause.getMessage(), cause);
            this.path = path;
            this.untracked = untracked;
        }

        /** Relative to the repository that the file is in. */
        public String path() {
            return path;
        }

        /** Whether Git neither tracks nor ignores it: then it is mostly output of a build that should be ignored. */
        public boolean untracked() {
            return untracked;
        }
    }

    /**
     * @param cleanAt the checked-out commit if the files are exactly those of it, else {@code null}
     * @param digest  stands for the commit and the content of every file that differs from it
     */
    private record Nested(String cleanAt, String digest) {
    }

    /** @param ignored untracked files in the source directories that Git ignores */
    private record Listing(Set<String> tracked, Set<String> untracked, Set<String> ignored) {
    }

    /**
     * @param tree entries of the commit, as {@code ls-tree} prints them
     * @param diff status and path in turn, as {@code diff --name-status} prints them
     */
    private record Differences(List<String> tree, List<String> diff) {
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
