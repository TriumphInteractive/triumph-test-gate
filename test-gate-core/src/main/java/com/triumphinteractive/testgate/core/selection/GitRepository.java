package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.LineEnding;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.policy.ConfigurationException;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.io.File;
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
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.regex.Matcher;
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
            "core.splitIndex=false", "core.safecrlf=false", "diff.autoRefreshIndex=true");

    private static final String GITLINK_MODE = "160000";
    private static final int ATTEMPTS = 3;
    /** Git writes carriage return and line feed where a setting says "native": its build for Windows does. */
    private static final boolean CRLF_IS_NATIVE = System.getProperty("os.name", "").startsWith("Windows");
    /** {@code i/<in the index> w/<in the working tree> attr/<attributes>}, a tab, and the path. */
    private static final Pattern EOL_ENTRY = Pattern.compile("i/(\\S*) +w/\\S* +attr/([^\t]*)\t(.*)",
            Pattern.DOTALL);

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
            scratch = scratch();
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
            GitRepository.delete(scratch);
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
     * The line ending with which a checkout of a commit writes each of its text files into this working tree.
     *
     * <p>A checkout changes line endings in one way only: it writes a line feed as carriage return and line feed,
     * and only in a file that has line feeds alone. So the answer follows from what the commit has and from whether
     * Git converts the path, which the attributes and two settings decide. Git says the first two for every file
     * ({@code ls-files --eol}, with an index of the commit). No filter runs, and no content leaves Git.
     *
     * @return path to the ending, for each regular file of the commit that Git takes for text with one kind of
     *         line ending, or with none. No entry for anything else, and none at all if a setting cannot be read
     */
    public Map<String, LineEnding> checkoutEndings(String commit) {
        requireCommit(commit);
        String autoCrlf = setting("core.autocrlf").orElse("false");
        boolean input = autoCrlf.equalsIgnoreCase("input");
        Result converts = run(Map.of(), null, "config", "--type=bool", "--get", "core.autocrlf");
        if (!input && converts.exitCode() > 1) {
            return Map.of();
        }
        boolean always = !input && text(converts.output()).strip().equals("true");
        String eol = setting("core.eol").orElse("native").toLowerCase(Locale.ROOT);
        boolean inText = always || !input && (eol.equals("crlf") || !eol.equals("lf") && CRLF_IS_NATIVE);
        List<String> entries;
        Path scratch = scratch();
        try {
            Map<String, String> environment = Map.of("GIT_INDEX_FILE", scratch.resolve("index").toString());
            run(environment, null, "read-tree", commit).checked();
            entries = split(run(environment, null, "ls-files", "--eol", "-z").checked());
        } finally {
            delete(scratch);
        }
        Map<String, LineEnding> endings = new HashMap<>();
        for (String entry : entries) {
            Matcher parts = EOL_ENTRY.matcher(entry);
            if (!parts.matches()) {
                throw new GitException("git ls-files --eol printed an entry that the gate does not know: " + entry);
            }
            LineEnding ending = checkoutEnding(parts.group(1), parts.group(2).strip().replaceAll(" +", " "), always,
                    inText);
            if (ending != null) {
                endings.put(parts.group(3), ending);
            }
        }
        return endings;
    }

    /**
     * @param inCommit   the line endings of the content in the commit, as Git names them: {@code lf}, {@code crlf},
     *                   {@code none}; {@code mixed}, {@code -text} for a binary file, empty for a link
     * @param attributes what the attributes say about the conversion of the path, as Git names it
     * @param always     Git converts a text file without such an attribute ({@code core.autocrlf=true})
     * @param inText     Git converts a file that an attribute calls text without naming its line ending
     * @return {@code null} if Git writes the content as it is and that is not one kind of line ending, or if the
     *         gate does not know the attributes
     */
    static LineEnding checkoutEnding(String inCommit, String attributes, boolean always, boolean inText) {
        if (inCommit.equals("none")) {
            return LineEnding.LF;
        }
        if (inCommit.equals("crlf")) {
            return LineEnding.CRLF;
        }
        if (!inCommit.equals("lf")) {
            return null;
        }
        Boolean converted = switch (attributes) {
            case "-text", "text eol=lf", "text=auto eol=lf" -> false;
            case "text eol=crlf", "text=auto eol=crlf" -> true;
            case "text", "text=auto" -> inText;
            case "" -> always;
            default -> null;
        };
        return converted == null ? null : converted ? LineEnding.CRLF : LineEnding.LF;
    }

    /** The value of a setting as it is written, empty if it is not set. */
    private Optional<String> setting(String name) {
        Result value = run(Map.of(), null, "config", "--get", name);
        return value.exitCode() == 0 ? Optional.of(text(value.output()).strip()) : Optional.empty();
    }

    /**
     * Where Git finds its hooks while the engine runs it: an empty directory outside of every working tree. Git runs
     * the filters of a repository when it compares files, and a filter such as that of Git LFS installs its hooks in
     * the directory that Git names. A path that no system has would be created inside of the working tree.
     */
    private static final class NoHooks {

        static final String DIRECTORY = scratch().toString().replace(File.separatorChar, '/');

        static {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> delete(Path.of(DIRECTORY)), "test-gate-git-hooks"));
        }
    }

    private static Path scratch() {
        try {
            return Files.createTempDirectory("test-gate-git");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path scratch) {
        try (var files = Files.list(scratch)) {
            for (Path file : files.toList()) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(scratch);
        } catch (IOException e) {
            scratch.toFile().deleteOnExit();
        }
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
        command.add("-c");
        command.add("core.hooksPath=" + NoHooks.DIRECTORY);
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
