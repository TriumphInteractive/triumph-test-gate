package com.triumphinteractive.testgate.buildchecks;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        CompletableFuture<byte[]> stdoutFuture = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
        CompletableFuture<byte[]> stderrFuture = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
        byte[] stdout;
        byte[] stderr;
        try {
            if (!process.waitFor(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS)) {
                throw timeout(root, process, stdoutFuture, stderrFuture);
            }
            stdout = awaitStream(stdoutFuture, deadlineNanos, root, process, stdoutFuture, stderrFuture);
            stderr = awaitStream(stderrFuture, deadlineNanos, root, process, stdoutFuture, stderrFuture);
            int exit = process.exitValue();
            if (exit != 0) {
                String err = new String(stderr, StandardCharsets.UTF_8).trim();
                throw new IllegalStateException("git ls-files failed in " + root
                        + (err.isEmpty() ? "" : ": " + err));
            }
        } catch (InterruptedException e) {
            cancel(process, stdoutFuture, stderrFuture);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running git ls-files in " + root, e);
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

    private static byte[] awaitStream(CompletableFuture<byte[]> future, long deadlineNanos, Path root,
            Process process, CompletableFuture<?> first, CompletableFuture<?> second)
            throws IOException, InterruptedException {
        try {
            return future.get(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw timeout(root, process, first, second);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof CompletionException ce && ce.getCause() != null) {
                cause = ce.getCause();
            }
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IllegalStateException("Failed reading git ls-files output in " + root, cause);
        }
    }

    private static long remainingMillis(long deadlineNanos) {
        return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    private static IllegalStateException timeout(Path root, Process process,
            CompletableFuture<?> first, CompletableFuture<?> second) {
        cancel(process, first, second);
        return new IllegalStateException("git ls-files timed out after " + TIMEOUT_SECONDS + "s in " + root);
    }

    private static void cancel(Process process, CompletableFuture<?> first, CompletableFuture<?> second) {
        process.destroyForcibly();
        first.cancel(true);
        second.cancel(true);
    }

    private static byte[] readAll(InputStream stream) {
        try (stream) {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new CompletionException(e);
        }
    }
}
