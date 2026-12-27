package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The classes of the project above and below a class. */
final class Relatives {

    private final List<Map<String, ClassInfo>> graphs = new ArrayList<>();
    private final List<DependencyGraph> commits;
    /** From a type to its direct subtypes, made for the first question. */
    private Map<String, Set<String>> heirs;

    Relatives(DependencyGraph base, DependencyGraph head) {
        commits = List.of(base, head);
        commits.forEach(graph -> graphs.add(graph.classes()));
    }

    /**
     * Whether a method that only one of the two has shares its name with a method that both have, with a field, with a
     * member of a relative, or with a dynamic call on an object of unknown type. What the compiler made has names of its
     * own.
     */
    boolean shareAName(ClassInfo before, ClassInfo after) {
        Set<String> onlyOne = new HashSet<>(before.methodDigests().keySet());
        Set<String> both = new HashSet<>(onlyOne);
        both.retainAll(after.methodDigests().keySet());
        onlyOne.addAll(after.methodDigests().keySet());
        onlyOne.removeAll(both);
        Set<String> names = names(onlyOne);
        names.removeIf(name -> name.indexOf('$') >= 0 || name.indexOf('<') >= 0);
        if (names.isEmpty()) {
            return false;
        }
        if (names.stream().anyMatch(name -> commits.stream()
                .anyMatch(graph -> graph.isCalledByName(before.name(), name)))) {
            return true;
        }
        Set<String> others = names(both);
        others.addAll(before.fields());
        others.addAll(after.fields());
        for (String relative : of(before.name())) {
            for (Map<String, ClassInfo> graph : graphs) {
                ClassInfo info = graph.get(relative);
                if (info != null) {
                    others.addAll(names(info.methodDigests().keySet()));
                    others.addAll(info.fields());
                }
            }
        }
        return names.stream().anyMatch(others::contains);
    }

    private Set<String> of(String type) {
        if (heirs == null) {
            heirs = new HashMap<>();
            for (Map<String, ClassInfo> graph : graphs) {
                graph.values().forEach(info -> info.supertypes().forEach(supertype ->
                        heirs.computeIfAbsent(supertype, key -> new HashSet<>()).add(info.name())));
            }
        }
        Set<String> result = new HashSet<>();
        collect(type, false, result);
        collect(type, true, result);
        result.remove(type);
        return result;
    }

    private void collect(String type, boolean below, Set<String> result) {
        Set<String> seen = new HashSet<>();
        Deque<String> open = new ArrayDeque<>(List.of(type));
        while (!open.isEmpty()) {
            String next = open.remove();
            if (seen.add(next)) {
                open.addAll(below ? heirs.getOrDefault(next, Set.of()) : supertypes(next));
            }
        }
        result.addAll(seen);
    }

    private Collection<String> supertypes(String type) {
        List<String> result = new ArrayList<>();
        for (Map<String, ClassInfo> graph : graphs) {
            ClassInfo info = graph.get(type);
            if (info != null) {
                result.addAll(info.supertypes());
            }
        }
        return result;
    }

    private static Set<String> names(Collection<String> methods) {
        Set<String> names = new HashSet<>();
        methods.forEach(method -> names.add(method.substring(0, method.indexOf('('))));
        return names;
    }
}
