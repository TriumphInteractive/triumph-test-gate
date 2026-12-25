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
import java.util.Arrays;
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
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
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
    private static final int CHECKOUT_PROCESSES = 4;
    private static final int CHECKOUT_FILES_PER_PROCESS = 200;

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
     * @param files      repository-relative paths of files on disk, as the caller found them. The state says which
     *                   of them no commit contains
     * @throws UnreadableFile if a file that differs cannot be read
     */
    public State capture(String baseCommit, Collection<String> files) throws IOException {
        try (Capture capture = new Capture()) {
            State last = look(baseCommit, files, capture);
            for (int attempt = 1;; attempt++) {
                State again = look(baseCommit, files, capture);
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
    private State look(String baseCommit, Collection<String> files, Capture capture) throws IOException {
        try {
            // The names of the files on disk do not depend on a commit.
            CompletableFuture<Set<String>> tracked = start(
                    () -> names(run(Map.of(), null, "ls-files", "-z").checked()));
            CompletableFuture<Set<String>> untracked = start(
                    () -> names(run(Map.of(), null, "ls-files", "-z", "--others", "--exclude-standard").checked()));
            String head = head();
            // The two comparisons run side by side.
            CompletableFuture<Differences> base = baseCommit == null || baseCommit.equals(head) ? null
                    : start(() -> capture.index(this, baseCommit).differences());
            Differences own = capture.index(this, head).differences();
            Assembly assembly = new Assembly(new Listing(join(tracked), join(untracked)), files, capture);
            Tree checkedOut = Tree.of(own.tree());
            SortedMap<String, Change> uncommitted = assembly.changes(checkedOut, own.diff());
            SortedMap<String, Change> sinceBase = base == null ? uncommitted
                    : assembly.changes(Tree.of(join(base).tree()), join(base).diff());
            return new State(head, uncommitted, sinceBase, assembly.local(checkedOut));
        } finally {
            // No process may still read an index when it is deleted.
            settle();
        }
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
        private final Collection<String> files;
        private final Capture capture;
        private final Map<String, Nested> nested = new HashMap<>();
        private final Map<String, String> digests = new HashMap<>();
        /** The files that the commit of a repository inside this one does not contain, with the path of it. */
        private final Set<String> nestedLocal = new HashSet<>();

        Assembly(Listing listing, Collection<String> files, Capture capture) {
            this.listing = listing;
            this.files = files;
            this.capture = capture;
        }

        /**
         * @param tree the compared commit
         * @param diff status and path in turn, as {@code diff --name-status} prints them
         */
        SortedMap<String, Change> changes(Tree tree, List<String> diff) throws IOException {
            Set<String> before = tree.paths();
            TreeMap<String, Status> statuses = new TreeMap<>();
            for (int i = 0; i < diff.size(); i += 2) {
                statuses.put(diff.get(i + 1), diff.get(i).equals("D") ? Status.DELETED : Status.MODIFIED);
            }
            add(statuses, listing.tracked(), before, Status.ADDED);
            add(statuses, listing.untracked(), before, Status.ADDED);
            addCaseOnlyRenames(statuses, before, listing.tracked());
            Map<String, String> states = addRepositories(statuses, tree.links());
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
         * The given files that the checked-out commit does not contain: Git ignores them, they are new, or their
         * name is spelled in another way than in the commit. A file of a submodule is contained if the commit of the
         * submodule contains it. Call it after {@link #changes}, which looks into the submodules.
         */
        SortedSet<String> local(Tree checkedOut) {
            SortedSet<String> local = new TreeSet<>();
            for (String file : files) {
                if (checkedOut.paths().contains(file)) {
                    continue;
                }
                Optional<String> submodule = checkedOut.links().keySet().stream()
                        .filter(link -> file.startsWith(link + "/") && nested.containsKey(link)).findFirst();
                if (submodule.isEmpty() || nestedLocal.contains(file)) {
                    local.add(file);
                }
            }
            return local;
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
         * with what Git says about it.
         */
        private Nested nested(String path) throws IOException {
            Nested known = nested.get(path);
            if (known == null) {
                String prefix = path + "/";
                List<String> inside = files.stream().filter(file -> file.startsWith(prefix))
                        .map(file -> file.substring(prefix.length())).toList();
                State state = open(root.resolve(path)).look(null, inside, capture);
                Map<String, Object> content = new TreeMap<>();
                content.put("commit", state.head());
                state.uncommitted().forEach((file, change) -> content.put("file " + file,
                        String.valueOf(change.digest())));
                state.local().forEach(file -> nestedLocal.add(prefix + file));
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
     * What a checkout of a commit writes for files of it: the content after the conversions that this working tree
     * is configured with, such as line endings. Git compares a file with a commit before these conversions, so two
     * files that it calls equal can still differ in their bytes.
     *
     * @param paths repository-relative
     * @return path to the SHA-256 of what Git would write, for each path that is a regular file of the commit. Not for
     *         a file of a repository inside this one, and not for a path that Git cannot take on one line
     */
    public Map<String, String> checkoutDigests(String commit, Collection<String> paths) {
        Map<String, String> blobs = new HashMap<>();
        for (String entry : split(run(Map.of(), null, "ls-tree", "-r", "-z", "--full-tree", requireCommit(commit))
                .checked())) {
            // <mode> <type> <object>, a tab, and the path
            int tab = entry.indexOf('\t');
            if (entry.startsWith("100")) {
                blobs.put(entry.substring(tab + 1), entry.substring(entry.lastIndexOf(' ', tab) + 1, tab));
            }
        }
        List<String> wanted = paths.stream().filter(path -> blobs.containsKey(path) && path.indexOf('\n') < 0
                && !path.startsWith(" ") && !path.startsWith("\t")).sorted().toList();
        // Git converts one file after the other, so a large number of them is split among several processes.
        int parts = Math.max(1, Math.min(CHECKOUT_PROCESSES, wanted.size() / CHECKOUT_FILES_PER_PROCESS));
        List<CompletableFuture<Map<String, String>>> answers = new ArrayList<>();
        for (int part = 0; part < parts; part++) {
            List<String> files = wanted.subList(part * wanted.size() / parts, (part + 1) * wanted.size() / parts);
            answers.add(start(() -> checkoutDigests(commit, files, blobs)));
        }
        Map<String, String> digests = new HashMap<>();
        try {
            for (CompletableFuture<Map<String, String>> answer : answers) {
                digests.putAll(join(answer));
            }
        } finally {
            settle();
        }
        return digests;
    }

    /** @param blobs path to the object of each file of the commit */
    private Map<String, String> checkoutDigests(String commit, List<String> files, Map<String, String> blobs) {
        Map<String, String> digests = new HashMap<>();
        if (files.isEmpty()) {
            return digests;
        }
        // Git prints the size of the object and not of what it writes, so a line that cannot be an object marks the
        // end of each file.
        String mark = "end-" + UUID.randomUUID();
        StringBuilder input = new StringBuilder();
        for (String path : files) {
            input.append(blobs.get(path)).append(' ').append(path).append('\n').append(mark).append('\n');
        }
        byte[] output = run(Map.of(), input.toString().getBytes(StandardCharsets.UTF_8), "cat-file", "--batch",
                "--filters").checked();
        byte[] end = ("\n" + mark + " missing\n").getBytes(StandardCharsets.UTF_8);
        int at = 0;
        for (String path : files) {
            int content = indexOf(output, new byte[] {'\n'}, at) + 1;
            int stop = content == 0 ? -1 : indexOf(output, end, content);
            if (stop < 0) {
                throw new GitException("git cat-file did not print " + path + " of " + commit + " as expected");
            }
            digests.put(path, Digests.sha256(Arrays.copyOfRange(output, content, stop)));
            at = stop + end.length;
        }
        return digests;
    }

    private static int indexOf(byte[] bytes, byte[] wanted, int from) {
        for (int i = Math.max(from, 0); i <= bytes.length - wanted.length; i++) {
            if (Arrays.equals(bytes, i, i + wanted.length, wanted, 0, wanted.length)) {
                return i;
            }
        }
        return -1;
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
        List<String> command = new ArrayList<>(List.of("git", "--no-pager", "--literal-pathspecs"));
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
            // Git answers while it still reads, so the answer is read while the input is written.
            CompletableFuture<byte[]> output = input == null ? null : start(() -> readAll(process.getInputStream()));
            try (OutputStream stdin = process.getOutputStream()) {
                if (input != null) {
                    stdin.write(input);
                }
            } catch (IOException e) {
                // Git ended before it read everything. Its exit code and its message say why.
                if (input == null) {
                    throw e;
                }
            }
            byte[] answer = output == null ? readAll(process.getInputStream()) : join(output);
            int exitCode = process.waitFor();
            return new Result(arguments[0], exitCode, answer,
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
     * @param local       those of the files that the caller named which the checked-out commit does not contain
     */
    public record State(String head, SortedMap<String, Change> uncommitted, SortedMap<String, Change> sinceBase,
            SortedSet<String> local) {

        /** Names the first thing that another look found different. */
        private String differenceFrom(State other) {
            if (!head.equals(other.head)) {
                return "the commit that is checked out";
            }
            return firstDifference(uncommitted, other.uncommitted)
                    .or(() -> firstDifference(sinceBase, other.sinceBase))
                    .or(() -> Stream.concat(local.stream().filter(file -> !other.local.contains(file)),
                            other.local.stream().filter(file -> !local.contains(file))).sorted().findFirst())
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

    private record Listing(Set<String> tracked, Set<String> untracked) {
    }

    /**
     * The files of a commit.
     *
     * @param links submodules with the commit that is recorded for each
     */
    private record Tree(Set<String> paths, Map<String, String> links) {

        /** @param entries as {@code ls-tree} prints them */
        static Tree of(List<String> entries) {
            Set<String> paths = new HashSet<>();
            Map<String, String> links = new TreeMap<>();
            for (String entry : entries) {
                // <mode> <type> <object>, a tab, and the path
                int tab = entry.indexOf('\t');
                String path = entry.substring(tab + 1);
                paths.add(path);
                if (entry.startsWith(GITLINK_MODE + " ")) {
                    links.put(path, entry.substring(entry.lastIndexOf(' ', tab) + 1, tab));
                }
            }
            return new Tree(paths, links);
        }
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
