package com.triumphinteractive.testgate.proof;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a proof ran on. Read when it starts: by then the plugins of this checkout are published, and the fixture is
 * copied next.
 *
 * @param commit full id of the checked-out commit
 * @param dirty  whether the checkout had a change or a new file that the commit does not contain
 */
record Revision(String commit, boolean dirty) {

    static Revision of(Path root) throws IOException, InterruptedException {
        return new Revision(git(root, "rev-parse", "HEAD"), !git(root, "status", "--porcelain").isEmpty());
    }

    /** With the names that the result of a measurement has, too. */
    void addTo(Map<String, Object> document) {
        document.put("gitRevision", commit);
        document.put("gitDirty", dirty);
    }

    @Override
    public String toString() {
        return commit + (dirty ? " with changes that are not in it" : "");
    }

    /** Uses the Git configuration of the user, which this checkout was made with, for example for line endings. */
    private static String git(Path root, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (process.waitFor() != 0) {
            throw new IllegalStateException(String.join(" ", command) + " failed");
        }
        return output;
    }
}
