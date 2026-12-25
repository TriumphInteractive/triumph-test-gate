package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What decides, apart from the code of the project, which tests a test task finds and what they run against.
 *
 * @param discovery patterns, filters, tags, and similar settings by name
 * @param excluded  classes in the class directories of the task that the task does not look at, nested ones on their own
 * @param classpath files of the runtime class path that the project does not build, in order, each as its name and its
 *                  digest
 */
public record TestTaskSetup(SortedMap<String, String> discovery, SortedSet<String> excluded, List<String> classpath) {

    public static TestTaskSetup parse(Object value, String name) {
        StrictObject in = new StrictObject(value, name);
        TestTaskSetup setup = new TestTaskSetup(in.stringMap("discovery"), in.set("excluded"), in.strings("classpath"));
        in.end();
        return setup;
    }

    Map<String, Object> toJson() {
        return Map.of("discovery", discovery, "excluded", excluded, "classpath", classpath);
    }

    /** What makes the other setup find other tests; empty if nothing does. Added and deleted classes do not count. */
    public List<String> discoveryDifferences(TestTaskSetup now, SortedSet<String> classesOfBoth) {
        SortedSet<String> names = new TreeSet<>(discovery.keySet());
        names.addAll(now.discovery.keySet());
        List<String> differences = new ArrayList<>();
        for (String name : names) {
            String before = discovery.get(name);
            String after = now.discovery.get(name);
            if (before == null || !before.equals(after)) {
                differences.add(name + " was " + before + " and is " + after);
            }
        }
        SortedSet<String> changed = new TreeSet<>();
        for (String type : classesOfBoth) {
            if (excluded.contains(type) != now.excluded.contains(type)) {
                changed.add(type);
            }
        }
        if (!changed.isEmpty()) {
            differences.add("other classes are left out: " + String.join(", ", changed));
        }
        return differences;
    }

    /** Files that are only on one of the two class paths; the order if that is the only difference. */
    public List<String> classpathDifferences(TestTaskSetup now) {
        if (classpath.equals(now.classpath)) {
            return List.of();
        }
        SortedMap<String, Integer> counts = new TreeMap<>();
        classpath.forEach(file -> counts.merge(file, 1, Integer::sum));
        now.classpath.forEach(file -> counts.merge(file, -1, Integer::sum));
        List<String> names = counts.entrySet().stream().filter(entry -> entry.getValue() != 0)
                .map(entry -> entry.getKey().replaceFirst(" [^ ]*$", "")).distinct().toList();
        return names.isEmpty() ? List.of("the order") : names;
    }
}
