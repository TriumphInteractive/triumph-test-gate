package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.selection.StrictObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What decides, apart from the code of the project, which tests a test task finds and what they run against.
 *
 * @param discovery patterns, filters, tags, and similar settings by name
 * @param excluded  classes in the class directories of the task that the task does not look at, nested ones on their own
 * @param classpath the runtime class path in order, as entries that do not depend on the machine: a file that the
 *                  project does not build as its name and its digest, a directory or jar of the project as its name
 *                  and what its source set does not explain, and a file that the manifest of a jar names after that
 *                  jar (section 10 of the contracts). The last word of an entry is not shown in a message.
 */
public record TestTaskSetup(SortedMap<String, String> discovery, SortedSet<String> excluded, List<String> classpath) {

    public static TestTaskSetup parse(Object value, String name) {
        StrictObject in = new StrictObject(value, name);
        TestTaskSetup setup = new TestTaskSetup(in.stringMap("discovery"), in.set("excluded"), in.strings("classpath"));
        in.end();
        return setup;
    }

    public Map<String, Object> toJson() {
        return Map.of("discovery", discovery, "excluded", excluded, "classpath", classpath);
    }

    /** Everything in which the other setup differs, for a message; empty if they are equal. */
    public List<String> differences(TestTaskSetup now) {
        SortedSet<String> classes = new TreeSet<>(excluded);
        classes.addAll(now.excluded);
        List<String> differences = new ArrayList<>(discoveryDifferences(now, classes));
        classpathDifferences(now).forEach(name -> differences.add("other on the class path: " + name));
        return differences;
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

    /**
     * Whether the filter of the task leaves out a class by its name, whatever is in it. Only patterns that begin with
     * {@code *} and end with the name of a class can say so here: any other one may mean a method. Gradle compares each
     * pattern with the name of a class and a method too, so an included name must not be how a member of the test ends.
     *
     * @param names  internal names of all classes
     * @param family the classes that decide which tests the class has
     */
    public boolean filterLeavesOut(String test, Set<String> names, Supplier<Collection<ClassInfo>> family) {
        List<String> excludes = patterns("filter.excludePatterns");
        List<String> includes = patterns("filter.includePatterns");
        if (excludes.stream().anyMatch(pattern -> namesClass(pattern, names) && matches(pattern, test))) {
            // Only the name of the class itself was compared here.
            return family.get().stream().noneMatch(info -> info.annotations().contains("org/junit/jupiter/api/Nested"));
        }
        if (includes.isEmpty() || !includes.stream()
                .allMatch(pattern -> namesClass(pattern, names) && !matches(pattern, test))) {
            return false;
        }
        Collection<ClassInfo> members = family.get();
        // A nested class can inherit a method, so each name goes with each member.
        List<String> suffixes = members.stream().flatMap(TestTaskSetup::members).distinct().toList();
        return !members.isEmpty()
                && Stream.concat(Stream.of(test), members.stream().map(info -> info.name().replace('/', '.')))
                .allMatch(name -> suffixes.stream().allMatch(member -> includes.stream()
                        .noneMatch(pattern -> matches(pattern, name + member))));
    }

    /** What a report can add to the name of the class: nothing, or a member. */
    private static Stream<String> members(ClassInfo info) {
        return Stream.of(Stream.of(""), info.methodDigests().keySet().stream()
                        .map(method -> "." + method.substring(0, method.indexOf('('))),
                info.spockFeatures().stream().map(feature -> "." + feature), info.fields().stream().map(field -> "." + field))
                .flatMap(part -> part);
    }

    /** The plugin writes a sorted JSON array. Anything else says nothing. */
    private List<String> patterns(String name) {
        String text = discovery.get(name);
        if (text == null) {
            return List.of();
        }
        try {
            return ((List<?>) CanonicalJson.parse(text)).stream().map(String.class::cast).toList();
        } catch (RuntimeException e) {
            return List.of("?");
        }
    }

    private static boolean namesClass(String pattern, Set<String> classes) {
        String last = pattern.substring(pattern.lastIndexOf('*') + 1);
        return pattern.startsWith("*") && !last.isEmpty() && !last.contains(".")
                && classes.stream().anyMatch(name -> name.substring(name.lastIndexOf('/') + 1).equals(last));
    }

    private static boolean matches(String pattern, String test) {
        return Pattern.matches(Stream.of(pattern.split("\\*", -1)).map(Pattern::quote)
                .collect(Collectors.joining(".*")), test);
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
