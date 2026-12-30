package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/** Tells which directories the inputs of a task are in. */
public final class ReadDirectories {

    private ReadDirectories() {
    }

    /**
     * @param directories absolute paths
     * @param inputs      files and directories. Asking for them can fail, for example if a task has yet to make them
     * @return the directories that an input is in or that an input contains, or all of them if the inputs are not known
     */
    public static Set<String> among(Collection<String> directories, Iterable<File> inputs) {
        Set<String> result = new TreeSet<>();
        try {
            for (File input : inputs) {
                String path = input.getAbsolutePath();
                for (String directory : directories) {
                    if (within(path, directory) || within(directory, path)) {
                        result.add(directory);
                    }
                }
            }
        } catch (RuntimeException e) {
            result.addAll(directories);
        }
        return result;
    }

    private static boolean within(String path, String directory) {
        return path.startsWith(directory) && (path.length() == directory.length()
                || path.charAt(directory.length()) == File.separatorChar);
    }
}
