package com.triumphinteractive.testgate.core.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the names of annotations and supertypes of one file, as far as that is possible without a class path.
 *
 * @param project         {@code null} if the classes of the project are not known
 * @param packageName     empty for the default package
 * @param imports         simple name or alias to the qualified name of each single import
 * @param declared        simple names of the types in the file
 * @param packages        imported on demand
 * @param memberTypes     classes whose static members are imported on demand
 * @param moduleImports   whether a whole module is imported
 * @param silentConflicts whether the language takes the first of several imports on demand that bring a name; otherwise
 *                        such a file does not compile
 */
record NameResolution(ProjectClasses project, String packageName, Map<String, String> imports, Set<String> declared,
                      List<String> packages, List<String> memberTypes, boolean moduleImports, boolean silentConflicts) {

    private static final Set<String> TEST_FRAMEWORKS = Set.of("org.junit", "org.junit.jupiter.api", "spock.lang");

    /** Returns a name that {@link KnownAnnotations} does not know if the meaning is unknown or a class of the project. */
    String resolve(String name) {
        // A type hides a package with the same name, so the first part of a qualified name is resolved too.
        int dot = name.indexOf('.');
        String first = dot < 0 ? name : name.substring(0, dot);
        String rest = dot < 0 ? "" : name.substring(dot);
        if (declared.contains(first)) {
            return "this file: " + name;
        }
        if (project != null && project.hasMember(first)) {
            return "member class: " + name;
        }
        String resolved;
        if (imports.containsKey(first)) {
            resolved = imports.get(first) + rest;
        } else if (project == null) {
            resolved = dot < 0 ? KnownAnnotations.resolveOnDemand(name, packages) : name;
        } else if (project.contains(packageName.isEmpty() ? first : packageName + "." + first)
                || packages.stream().anyMatch(it -> project.contains(it + "." + first))) {
            return "project class: " + name;
        } else {
            resolved = dot < 0 ? resolveOnDemand(name) : name;
        }
        return project != null && project.contains(resolved) ? "project class: " + resolved : resolved;
    }

    /** Whether an undotted name means {@code expected} for certain, not only if no other file interferes. */
    boolean proves(String name, String expected) {
        return (project != null || name.contains(".") || imports.containsKey(name)) && resolve(name).equals(expected);
    }

    /** No class of the project has the name, so only libraries can bring it. */
    private String resolveOnDemand(String name) {
        String candidate = KnownAnnotations.resolveOnDemand(name, packages);
        if (!silentConflicts || !candidate.contains(".")) {
            return candidate;
        }
        List<String> others = new ArrayList<>(packages);
        others.remove(candidate.substring(0, candidate.lastIndexOf('.')));
        others.removeIf(project::hasPackage);
        if (candidate.startsWith("java.lang.")) {
            others.removeAll(TEST_FRAMEWORKS);
        }
        boolean certain = others.isEmpty() && memberTypes.stream().allMatch(project::contains) && !moduleImports;
        return certain ? candidate : name;
    }
}
