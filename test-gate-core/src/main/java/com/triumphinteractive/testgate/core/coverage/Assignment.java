package com.triumphinteractive.testgate.core.coverage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import com.triumphinteractive.testgate.core.selection.StrictObject;

/**
 * What one part of a split recording runs. A test task that is in neither member gets nothing.
 *
 * @param classes test task path to the test classes that the part has of it, never an empty set
 * @param whole   test tasks that the part has completely, also tests that the graph does not know
 */
public record Assignment(SortedMap<String, SortedSet<String>> classes, SortedSet<String> whole) {

    /** In the place of the classes of a task: all of it. */
    public static final String ALL = "*";

    /** @throws JsonException if a list is empty or names a class twice, or if there is no task at all */
    public static Assignment parse(Object value, String name) {
        SortedMap<String, SortedSet<String>> classes = new TreeMap<>();
        SortedSet<String> whole = new TreeSet<>();
        CanonicalJson.object(value, name).forEach((task, given) -> {
            if (ALL.equals(given)) {
                whole.add(task);
                return;
            }
            SortedSet<String> tests = StrictObject.distinct(given, task);
            if (tests.isEmpty()) {
                throw new JsonException("The list of " + task + " is empty. Leave out a task that gets nothing.");
            }
            classes.put(task, tests);
        });
        if (classes.isEmpty() && whole.isEmpty()) {
            throw new JsonException("'" + name + "' names no test task");
        }
        return new Assignment(classes, whole);
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new TreeMap<>(classes);
        whole.forEach(task -> json.put(task, ALL));
        return json;
    }

    public boolean has(String task) {
        return whole.contains(task) || classes.containsKey(task);
    }

    public boolean has(String task, String test) {
        return whole.contains(task) || classes.containsKey(task) && classes.get(task).contains(test);
    }

    /**
     * Why this cannot be a part of a recording.
     *
     * @param lists every participating test task with the test classes that there are to give
     */
    public List<String> problems(SortedMap<String, SortedSet<String>> lists) {
        return problems(lists, "The list of this checkout");
    }

    /** @param source what a message calls the lists */
    public List<String> problems(SortedMap<String, SortedSet<String>> lists, String source) {
        List<String> problems = new ArrayList<>();
        SortedSet<String> tasks = new TreeSet<>(classes.keySet());
        tasks.addAll(whole);
        for (String task : tasks) {
            if (!lists.containsKey(task)) {
                problems.add(task + " is not one of the test tasks that take part: " + lists.keySet());
                continue;
            }
            SortedSet<String> unknown = new TreeSet<>(classes.getOrDefault(task, new TreeSet<>()));
            unknown.removeAll(lists.get(task));
            if (!unknown.isEmpty()) {
                problems.add(source + " does not have " + String.join(", ", unknown) + " of " + task);
            }
        }
        return problems;
    }
}
