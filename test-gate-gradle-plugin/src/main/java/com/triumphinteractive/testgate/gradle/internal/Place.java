package com.triumphinteractive.testgate.gradle.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * A file or directory, as it is written and where it leads to: a link, another case, or a short name can stand for the
 * same file.
 */
public record Place(Path path, Path real) {

    /** @throws IOException for example at a link that leads nowhere */
    public static Place of(Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        return new Place(normalized, real(normalized));
    }

    /** Whether one is the other, or in it. */
    public boolean overlaps(Place other) {
        return overlap(path, other.path) || overlap(path, other.real) || overlap(real, other.path)
                || overlap(real, other.real);
    }

    /** Whether this is the directory, or in it. */
    public boolean isIn(Place directory) {
        return path.startsWith(directory.path) || path.startsWith(directory.real) || real.startsWith(directory.path)
                || real.startsWith(directory.real);
    }

    private static boolean overlap(Path one, Path other) {
        return one.startsWith(other) || other.startsWith(one);
    }

    /**
     * Also for a file that does not exist: the place where it would be. Without {@code Files.exists}, which Gradle
     * takes for an input of the configuration, so each new output would need a new entry of the configuration cache.
     */
    private static Path real(Path path) throws IOException {
        for (Path there = path; there != null; there = there.getParent()) {
            try {
                return there.toRealPath().resolve(there.relativize(path));
            } catch (NoSuchFileException missing) {
                if (isThere(there)) {
                    throw missing;
                }
            }
        }
        return path;
    }

    private static boolean isThere(Path path) throws IOException {
        try {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException missing) {
            return false;
        }
    }
}
