package com.triumphinteractive.testgate.core.selection;

/**
 * Difference between the baseline commit and the working tree. A rename is a deletion and an addition.
 *
 * @param path repository-relative path with forward slashes
 */
public record ChangedFile(String path, Status status) implements Comparable<ChangedFile> {

    public enum Status {
        ADDED,
        MODIFIED,
        DELETED,
        /** Left the source directories without a deletion on disk. */
        EXCLUDED
    }

    @Override
    public int compareTo(ChangedFile other) {
        return path.compareTo(other.path);
    }
}
