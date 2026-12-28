package com.triumphinteractive.testgate.core.coverage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;

/** Reads and writes {@code coverage.json}. Reading accepts exactly what {@link #write} produces. */
public final class CoverageJson {

    private CoverageJson() {
    }

    public static String write(CoverageBaseline baseline) {
        return CanonicalJson.write(toJson(baseline));
    }

    public static void writeFile(Path file, CoverageBaseline baseline) throws IOException {
        CanonicalJson.writeFile(file, toJson(baseline));
    }

    /** @throws JsonException if the file is anything but a canonical coverage document */
    public static CoverageBaseline readFile(Path file) throws IOException {
        return parse(Files.readString(file), file.toString());
    }

    /**
     * @param name what a message calls the document
     * @throws JsonException if the text is anything but a canonical coverage document
     */
    public static CoverageBaseline parse(String text, String name) {
        CoverageBaseline baseline = fromJson(CanonicalJson.parseObject(text));
        // Also rejects unknown members, unsorted arrays, duplicates, and other formatting.
        if (!write(baseline).equals(text)) {
            throw new JsonException("Not a canonical coverage document: " + name);
        }
        return baseline;
    }

    /** @param results test task to test class to its results, as {@link #inventory} reads them */
    public static Map<String, Object> toJson(SortedMap<String, SortedMap<String, TestCounts>> results) {
        Map<String, Object> inventory = new TreeMap<>();
        results.forEach((task, classes) -> {
            Map<String, Object> counts = new TreeMap<>();
            classes.forEach((name, count) -> counts.put(name, Map.of(
                    "tests", count.tests(),
                    "skipped", count.skipped(),
                    "failed", count.failed(),
                    "methods", count.methods(),
                    "skippedMethods", count.skippedMethods())));
            inventory.put(task, counts);
        });
        return inventory;
    }

    public static SortedMap<String, SortedMap<String, TestCounts>> inventory(Object value, String name) {
        return map(value, name, (classes, task) -> map(classes, task, CoverageJson::counts));
    }

    private static Map<String, Object> toJson(CoverageBaseline baseline) {
        Map<String, Object> testTasks = new TreeMap<>();
        baseline.testTasks().forEach((task, setup) -> testTasks.put(task, setup.toJson()));
        Map<String, Object> json = new TreeMap<>();
        json.put("schemaVersion", CoverageBaseline.SCHEMA_VERSION);
        json.put("commitSha", baseline.commitSha());
        json.put("toolchain", baseline.toolchain());
        json.put("bootMethods", baseline.taskBoot());
        json.put("initialized", baseline.initialized());
        json.put("testCoverage", baseline.testCoverage());
        json.put("contextTests", baseline.contextTests());
        json.put("compilingTests", baseline.compilingTests());
        json.put("inventory", toJson(baseline.inventory()));
        json.put("testTasks", testTasks);
        json.put("sourceFiles", baseline.sourceFiles());
        return json;
    }

    private static CoverageBaseline fromJson(Map<String, Object> json) {
        // The version comes first, so that a document of another version is reported as such.
        long version = CanonicalJson.number(json.get("schemaVersion"), "schemaVersion");
        if (version != CoverageBaseline.SCHEMA_VERSION) {
            throw new JsonException("Unsupported schemaVersion " + version + " of the coverage, this version of the gate "
                    + "reads " + CoverageBaseline.SCHEMA_VERSION + ".");
        }
        requireMembers(json, Set.of("schemaVersion", "commitSha", "toolchain", "bootMethods", "initialized",
                "testCoverage", "contextTests", "compilingTests", "inventory", "testTasks", "sourceFiles"), "document");
        SortedMap<String, SortedMap<String, SortedSet<String>>> boot = map(json.get("bootMethods"), "bootMethods",
                (classes, task) -> map(classes, task, CoverageJson::set));
        return new CoverageBaseline(
                CanonicalJson.string(json.get("commitSha"), "commitSha"),
                map(json.get("toolchain"), "toolchain", CanonicalJson::string),
                CoverageBaseline.union(boot),
                set(json.get("initialized"), "initialized"),
                map(json.get("testCoverage"), "testCoverage", CoverageJson::set),
                set(json.get("contextTests"), "contextTests"),
                set(json.get("compilingTests"), "compilingTests"),
                inventory(json.get("inventory"), "inventory"),
                map(json.get("testTasks"), "testTasks", TestTaskSetup::parse),
                map(json.get("sourceFiles"), "sourceFiles", CanonicalJson::string),
                boot);
    }

    private static TestCounts counts(Object value, String name) {
        Map<String, Object> json = CanonicalJson.object(value, name);
        requireMembers(json, Set.of("tests", "skipped", "failed", "methods", "skippedMethods"), name);
        return new TestCounts(count(json.get("tests"), "tests"), count(json.get("skipped"), "skipped"),
                count(json.get("failed"), "failed"), map(json.get("methods"), "methods", CoverageJson::countsByName),
                map(json.get("skippedMethods"), "skippedMethods", CoverageJson::countsByName));
    }

    private static SortedMap<String, Integer> countsByName(Object value, String className) {
        return map(value, className, CoverageJson::count);
    }

    static <T> SortedMap<String, T> map(Object value, String name, BiFunction<Object, String, T> item) {
        SortedMap<String, T> result = new TreeMap<>();
        CanonicalJson.object(value, name).forEach((key, entry) -> result.put(key, item.apply(entry, key)));
        return result;
    }

    static SortedSet<String> set(Object value, String name) {
        return new TreeSet<>(CanonicalJson.strings(value, name));
    }

    static void requireMembers(Map<String, Object> json, Set<String> names, String name) {
        if (!json.keySet().equals(names)) {
            throw new JsonException("Expected the members " + new TreeSet<>(names) + " in '" + name + "' but found "
                    + json.keySet());
        }
    }

    static int count(Object value, String name) {
        long number = CanonicalJson.number(value, name);
        if (number < 0 || number > Integer.MAX_VALUE) {
            throw new JsonException("Not a count: '" + name + "'");
        }
        return (int) number;
    }
}
