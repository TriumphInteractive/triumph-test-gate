package com.triumphinteractive.testgate.core.graph;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** The kinds of links to a directory that a test creates, where this system and this user can. */
public enum Links {

    /** A symbolic link. Windows lets only some users create one. */
    SYMBOLIC {
        @Override
        public boolean create(Path link, Path target) throws IOException {
            try {
                Files.createSymbolicLink(link, target);
                return true;
            } catch (FileSystemException | UnsupportedOperationException e) {
                if (WINDOWS) {
                    return false;
                }
                throw e;
            }
        }
    },

    /** A junction of Windows. Every user can create one, and Java does not call it a symbolic link. */
    JUNCTION {
        @Override
        public boolean create(Path link, Path target) throws IOException, InterruptedException {
            if (!WINDOWS) {
                return false;
            }
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(),
                    target.toAbsolutePath().normalize().toString()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            if (process.waitFor() != 0) {
                throw new IOException("mklink failed: " + output);
            }
            return true;
        }
    };

    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");

    /**
     * @param link where the link is created
     * @param target the absolute path of the directory that it leads to
     * @return whether there is a link now. Without one, nothing was created
     */
    public abstract boolean create(Path link, Path target) throws IOException, InterruptedException;

    /** @return whether a link of some kind was created */
    public static boolean createAny(Path link, Path target) throws IOException, InterruptedException {
        return SYMBOLIC.create(link, target) || JUNCTION.create(link, target);
    }
}
