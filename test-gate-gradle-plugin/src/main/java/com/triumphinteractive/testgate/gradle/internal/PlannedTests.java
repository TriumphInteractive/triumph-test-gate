package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.GradleException;

/**
 * What {@code selection.json} says about one test task.
 *
 * @param full  run everything, also tests that the plan does not know
 * @param tests selected top-level test classes
 */
public record PlannedTests(String planId, boolean full, Set<String> tests) {

    /** The id that the engine gave the plan. Each plan has another one. */
    public static String planId(File selection) {
        return planId(selection, json(selection));
    }

    private static Map<?, ?> json(File selection) {
        if (!selection.isFile()) {
            throw new GradleException("The test gate is active, but there is no plan at " + selection
                    + ". Did testGatePlan fail?");
        }
        return Json.read(selection);
    }

    private static String planId(File selection, Map<?, ?> json) {
        if (!(json.get("planId") instanceof String planId) || planId.isBlank()) {
            throw new GradleException("No planId in " + selection);
        }
        return planId;
    }

    /** What the reasons of the plan with a code say. */
    public static List<String> reasons(File selection, String code) {
        List<String> result = new ArrayList<>();
        if (json(selection).get("escalations") instanceof Collection<?> reasons) {
            for (Object reason : reasons) {
                if (reason instanceof Map<?, ?> entry && code.equals(entry.get("code"))
                        && entry.get("message") instanceof String message) {
                    result.add(message);
                }
            }
        }
        return result;
    }

    public static PlannedTests read(File selection, String taskPath) {
        Map<?, ?> json = json(selection);
        String planId = planId(selection, json);
        if (!(json.get("selectedTests") instanceof Map<?, ?> selected)) {
            throw new GradleException("No selectedTests in " + selection);
        }
        boolean full = switch (String.valueOf(json.get("decision"))) {
            case "FULL" -> true;
            case "SCOPED" -> false;
            default -> throw new GradleException("No valid decision in " + selection);
        };
        Set<String> tests = new HashSet<>();
        Object own = selected.get(taskPath);
        if (own instanceof Collection<?> names) {
            for (Object name : names) {
                if (!(name instanceof String test)) {
                    throw new GradleException("Not a test class in " + selection + ": " + name);
                }
                tests.add(test);
            }
        } else if (own != null) {
            throw new GradleException("The selected tests of " + taskPath + " are not a list in " + selection);
        }
        return new PlannedTests(planId, full, Set.copyOf(tests));
    }

    public boolean nothingToRun() {
        return !full && tests.isEmpty();
    }

    /** @param classFile path of a class file relative to its class directory, with forward slashes */
    public boolean includes(String classFile) {
        if (full || !classFile.endsWith(".class")) {
            return true;
        }
        String name = classFile.substring(0, classFile.length() - ".class".length()).replace('/', '.');
        // A dollar sign is legal in the name of a top-level class, so every prefix is tried.
        for (int end = name.length(); end > 0; end = name.lastIndexOf('$', end - 1)) {
            if (tests.contains(name.substring(0, end))) {
                return true;
            }
        }
        return false;
    }
}
