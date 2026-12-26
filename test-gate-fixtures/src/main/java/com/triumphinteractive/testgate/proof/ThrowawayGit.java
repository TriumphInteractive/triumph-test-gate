package com.triumphinteractive.testgate.proof;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Git for the repositories that tests and proofs create and throw away. The configuration of the user has no part in
 * it: a setting such as {@code core.hooksPath} would start the hooks of the user, and with them a shell, for each commit.
 *
 * <p>The engine under test is not started through this class. It sees the configuration that every user has, apart from
 * what the repository itself sets.
 */
public final class ThrowawayGit {

    /** In the place of the configuration of the user, so that it holds for clones and submodules too. */
    private static final String GLOBAL = """
            [user]
            \tname = Test
            \temail = test@example.com
            [commit]
            \tgpgSign = false
            [gc]
            \tauto = 0
            [maintenance]
            \tauto = false
            [protocol "file"]
            \tallow = always
            """;
    /** For each new repository, because the engine reads the configuration of the user where the repository has none. */
    private static final String LOCAL = """
            [core]
            \tautocrlf = false
            [gc]
            \tauto = 0
            [maintenance]
            \tauto = false
            """;

    /** The files that one JVM needs: the configuration, and an empty repository to copy. */
    private static final class Shared {
        static final Path DIRECTORY = create();
        static final Path CONFIGURATION = DIRECTORY.resolve("config");
        static final Path EMPTY = DIRECTORY.resolve("empty");

        private static Path create() {
            try {
                Path directory = Files.createTempDirectory("throwaway-git");
                Path configuration = Files.writeString(directory.resolve("config"), GLOBAL);
                Path empty = Files.createDirectory(directory.resolve("empty"));
                execute(configuration, empty, "init", "-q", "-b", "main", "--template=");
                Files.writeString(empty.resolve(".git/config"), LOCAL, StandardOpenOption.APPEND);
                try (Stream<Path> files = Files.walk(directory)) {
                    // The last one that is registered goes first.
                    files.forEach(file -> file.toFile().deleteOnExit());
                }
                return directory;
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException("Cannot create an empty repository", e);
            }
        }
    }

    private ThrowawayGit() {
    }

    /** Creates a repository without a commit on the branch {@code main}. Does nothing if there is one already. */
    public static void init(Path repository) throws IOException {
        Path target = repository.resolve(".git");
        if (Files.exists(target)) {
            return;
        }
        Files.createDirectories(repository);
        Path source = Shared.EMPTY.resolve(".git");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Files.copy(file, target.resolve(source.relativize(file).toString()));
            }
        }
    }

    /**
     * Commits every file that is not ignored.
     *
     * @return the id of the commit
     */
    public static String commitAll(Path repository, String message) throws IOException, InterruptedException {
        run(repository, "add", "-A");
        run(repository, "commit", "-q", "--allow-empty", "-m", message);
        return head(repository);
    }

    /** The commit that is checked out, from the files of an ordinary repository, else from Git. */
    public static String head(Path repository) throws IOException, InterruptedException {
        Path directory = repository.resolve(".git");
        Path head = directory.resolve("HEAD");
        if (Files.isRegularFile(head)) {
            String text = Files.readString(head).strip();
            Path branch = text.startsWith("ref: ") ? directory.resolve(text.substring("ref: ".length())) : null;
            if (branch == null) {
                return text;
            }
            if (Files.isRegularFile(branch)) {
                return Files.readString(branch).strip();
            }
        }
        return run(repository, "rev-parse", "HEAD").strip();
    }

    /** @return the output, including that for errors */
    public static String run(Path directory, String... arguments) throws IOException, InterruptedException {
        return execute(Shared.CONFIGURATION, directory, arguments);
    }

    private static String execute(Path configuration, Path directory, String... arguments)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        // A test can run in a hook, which has the repository of the user in its environment.
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_") && !name.startsWith("GIT_TRACE"));
        builder.environment().put("GIT_CONFIG_GLOBAL", configuration.toString());
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IllegalStateException(command + ": " + output);
        }
        return output;
    }
}
