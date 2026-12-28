package com.triumphinteractive.testgate.core.selection;

import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What a plan means for each test task, by the class files that the task looks at. The plan keeps it, so that the
 * verdict goes by what was there when the tests were selected.
 *
 * @param tasksToFinish test tasks that have a class file to run and so must show that they finished. In a full run
 *                      these are also tasks without a known test: only a task that finished shows that no other test
 *                      engine finds one
 * @param notLookedAt   test task to the selected classes of which it looks at no class file, not even of a nested
 *                      class. The task cannot run them, and tasks without such a class are missing
 */
public record RunnableTests(SortedSet<String> tasksToFinish, SortedMap<String, SortedSet<String>> notLookedAt) {

    private static final String CLASS = ".class";

    /** @param candidates test task to the class files that it looks at, relative to their class directory */
    public static RunnableTests of(Selection selection, SortedMap<String, SortedSet<String>> candidates) {
        SortedSet<String> tasksToFinish = new TreeSet<>();
        SortedMap<String, SortedSet<String>> notLookedAt = new TreeMap<>();
        candidates.forEach((task, files) -> {
            SortedSet<String> selected = selection.selectedTests().getOrDefault(task, new TreeSet<>());
            SortedSet<String> rest = new TreeSet<>(selected);
            files.forEach(file -> removeWithEnclosing(rest, file));
            if (selection.decision() == Decision.FULL ? !files.isEmpty() : rest.size() < selected.size()) {
                tasksToFinish.add(task);
            }
            if (!rest.isEmpty()) {
                notLookedAt.put(task, rest);
            }
        });
        return new RunnableTests(tasksToFinish, notLookedAt);
    }

    /** A task that gets a class also gets its nested ones. A top-level class can have a dollar sign in its name. */
    private static void removeWithEnclosing(SortedSet<String> classes, String classFile) {
        String name = classFile.substring(0, classFile.length() - CLASS.length()).replace('/', '.');
        for (int end = name.length(); end > 0; end = name.lastIndexOf('$', end - 1)) {
            classes.remove(name.substring(0, end));
        }
    }
}
