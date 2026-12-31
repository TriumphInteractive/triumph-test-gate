package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Links to directories. Close it first: whoever empties the temporary directory must not go through them. */
public final class TestLinks implements AutoCloseable {

    private final List<Path> links = new ArrayList<>();

    /** A junction on Windows, which needs no rights. */
    public void add(Path link, Path target) throws Exception {
        if (File.separatorChar == '\\') {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor(), output);
        } else {
            Files.createSymbolicLink(link, target);
        }
        links.add(link);
    }

    @Override
    public void close() throws IOException {
        for (Path link : links) {
            Files.delete(link);
        }
    }
}
