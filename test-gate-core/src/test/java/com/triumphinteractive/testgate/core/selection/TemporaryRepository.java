package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.proof.ThrowawayGit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A real Git repository for tests. */
public final class TemporaryRepository {

    public final Path root;

    public TemporaryRepository(Path root) throws Exception {
        this.root = root;
        ThrowawayGit.init(root);
    }

    public Path write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    public void delete(String path) throws IOException {
        Files.delete(root.resolve(path));
    }

    public String commit() throws Exception {
        return ThrowawayGit.commitAll(root, "change");
    }

    public String git(String... arguments) throws Exception {
        return ThrowawayGit.run(root, arguments);
    }
}
