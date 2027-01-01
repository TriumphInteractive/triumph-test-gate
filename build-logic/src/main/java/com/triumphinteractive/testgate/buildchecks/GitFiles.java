package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** Runs {@code git ls-files -z} without shell quoting so every path is returned verbatim. */
final class GitFiles {

    private static final long TIMEOUT_SECONDS = 30;

    private GitFiles() {
    }

    static List<String> lsFiles(Path root, String... args) throws IOException {
        List<String> command = new ArrayList<>(args.length + 5);
        command.add("git");
        command.add("-C");
        command.add(root.toAbsolutePath().normalize().toString());
        command.add("ls-files");
        command.add("-z");
        for (String arg : args) {
            command.add(arg);
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(false);
        Process process = builder.start();
        process.getOutputStream().close();
        CompletableFuture<byte[]> stdoutFuture = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
        CompletableFuture<byte[]> stderrFuture = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
        byte[] stdout;
        byte[] stderr;
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("git ls-files timed out after " + TIMEOUT_SECONDS + "s in " + root);
            }
            stdout = stdoutFuture.join();
            stderr = stderrFuture.join();
            int exit = process.exitValue();
            if (exit != 0) {
                String err = new String(stderr, StandardCharsets.UTF_8).trim();
                throw new IllegalStateException("git ls-files failed in " + root
                        + (err.isEmpty() ? "" : ": " + err));
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running git ls-files in " + root, e);
        } catch (CompletionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IllegalStateException("Failed reading git ls-files output in " + root, e.getCause());
        } finally {
            process.destroy();
        }
        List<String> result = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < stdout.length; i++) {
            if (stdout[i] == 0) {
                if (i > start) {
                    result.add(new String(stdout, start, i - start, StandardCharsets.UTF_8));
                }
                start = i + 1;
            }
        }
        if (start < stdout.length) {
            result.add(new String(stdout, start, stdout.length - start, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static byte[] readAll(java.io.InputStream stream) {
        try (stream) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new CompletionException(e);
        }
    }
}
