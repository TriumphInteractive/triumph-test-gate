package com.triumphinteractive.testgate.core.selection;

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
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Read-only access to a repository through the {@code git} executable.
 *
 * <p>Differences are found with a temporary index that is filled from the commit. The index of the user is not
 * trusted, because its flags {@code assume-unchanged} and {@code skip-worktree} hide edits.
 */
public final class GitRepository {

    /** What {@link ConfigurationException} names instead of an option of the build. */
    private static final String REPOSITORY = "repository";
    private static final Pattern COMMIT =Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final List<String> SETTINGS = List.of(
            "core.quotepath=false", "core.fsmonitor=false", "core.untrackedCache=false", "core.sparseCheckout=false",
            "core.splitIndex=false", "core.safecrlf=false", "core.hooksPath=/dev/null", "diff.autoRefreshIndex=true");

    private static final Executor THREADS = call -> Thread.ofPlatform().daemon().name("test-gate-git").start(call);

    private final Path root;
    private final Queue<CompletableFuture<?>> calls = new ConcurrentLinkedQueue<>();

    private GitRepository(Path root) {
        this.root = root;
    }

    /** @param root top level of the working tree */
    public static GitRepository open(Path root) {
        GitRepository git = new GitRepository(root);
        Result found = git.run(Map.of(), null, "rev-parse", "--show-prefix");
        if (found.exitCode() != 0) {
            throw new ConfigurationException(REPOSITORY, root + " is not in a Git working tree. The gate compares the "
                    + "files with a commit. Git said: " + found.error());
        }
        if (!git.text(found.output()).isBlank()) {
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
        try {
            return changes(commit, listFiles(sourceDirs));
        } finally {
            settle();
        }
    }

    /**
     * The checked-out commit with what differs from it, and what differs from {@code baseCommit}. The two comparisons
     * run side by side.
     *
     * @param baseCommit {@code null} to compare with the checked-out commit only
     */
    Comparison compare(String baseCommit, Collection<String> sourceDirs) {
        try {
            CompletableFuture<Listing> files = listFiles(sourceDirs);
            CompletableFuture<List<ChangedFile>> sinceBase = baseCommit == null ? null
                    : start(() -> changes(baseCommit, files));
            String head = head();
            List<ChangedFile> uncommitted = head.equals(baseCommit) ? join(sinceBase) : changes(head, files);
            return new Comparison(head, uncommitted, sinceBase == null ? uncommitted : join(sinceBase), join(files));
        } finally {
            settle();
        }
    }

    /**
     * Starts to list the names of the files on disk. They do not depend on a commit, so one listing serves several
     * comparisons.
     */
    private CompletableFuture<Listing> listFiles(Collection<String> sourceDirs) {
        CompletableFuture<Set<String>> tracked = start(() -> names(run(Map.of(), null, "ls-files", "-z").checked()));
        CompletableFuture<Set<String>> untracked = start(
                () -> names(run(Map.of(), null, "ls-files", "-z", "--others", "--exclude-standard").checked()));
        return start(() -> {
            List<String> visibleDirs = withoutIgnored(sourceDirs);
            Set<String> inSources = Set.of();
            if (!visibleDirs.isEmpty()) {
                List<String> command = new ArrayList<>(List.of("ls-files", "-z", "--others", "--"));
                command.addAll(visibleDirs);
                inSources = names(run(Map.of(), null, command.toArray(String[]::new)).checked());
            }
            return new Listing(join(tracked), join(untracked), inSources);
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

    private List<ChangedFile> changes(String commit, CompletableFuture<Listing> files) {
        Path scratch = null;
        try {
            scratch = Files.createTempDirectory("test-gate-git");
            Map<String, String> index = Map.of("GIT_INDEX_FILE", scratch.resolve("index").toString());
            String tree = requireCommit(commit);
            // From the commit and not from the index, which the next commands write.
            CompletableFuture<Set<String>> names = start(() -> names(
                    run(Map.of(), null, "ls-tree", "-r", "-z", "--name-only", "--full-tree", tree).checked()));
            run(index, null, "read-tree", tree).checked();
            // A new index knows no file, and the comparison would read each one twice: to compare it, and to note
            // that it is the same. Noting it first leaves one read.
            run(index, null, "update-index", "-q", "--refresh").checked();
            TreeMap<String, Status> changes = new TreeMap<>();
            List<String> fields = split(run(index, null, "diff", "--name-status", "-z", "--no-renames", "--no-ext-diff",
                    "--no-textconv", "--no-color", "--no-relative", "--ignore-submodules=none").checked());
            for (int i = 0; i < fields.size(); i += 2) {
                changes.put(fields.get(i + 1), fields.get(i).equals("D") ? Status.DELETED : Status.MODIFIED);
            }
            Set<String> before = join(names);
            Listing listing = join(files);
            add(changes, listing.tracked(), before, Status.ADDED);
            add(changes, listing.untracked(), before, Status.ADDED);
            add(changes, listing.inSources(), before, Status.GIT_IGNORED);
            addCaseOnlyRenames(changes, before, listing.tracked());
            return changes.entrySet().stream().map(entry -> new ChangedFile(entry.getKey(), entry.getValue())).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteScratch(scratch);
        }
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
    record Comparison(String head, List<ChangedFile> uncommitted, List<ChangedFile> sinceBase, Listing listing) {
    }

    /** @param inSources untracked files below source directories, whether Git ignores them or not */
    record Listing(Set<String> tracked, Set<String> untracked, Set<String> inSources) {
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
