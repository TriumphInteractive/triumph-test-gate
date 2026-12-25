package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The test classes that ran a reported class.
 *
 * <p>A report names a test by the class that declares it. For a nested class that is its own name, such as
 * {@code p.Base$Cases}, also if a test class runs it because it inherits it from {@code p.Base}. JUnit runs such a
 * class once for every test class that inherits it, and nothing in a report says for which one: Gradle 9.9.4 writes a
 * file for each run ({@code TEST-p.Base$Cases-1.xml}), Gradle 9.0.0 one file with all of them.
 *
 * <p>The graph knows which test classes can run a nested class: discovery records a {@code test} edge to every
 * container that it visits. Which of them ran in a task is known from outside: a recording names them in its shards,
 * and a checked run has the classes that were selected. With one such class the results of the nested class are its
 * results. With several, a result is evidence for none of them in particular: the entry of each of them lists the
 * results of the nested class, which are the same results every time and not one set for each class. A checked run
 * compares them once, for all of these classes together, and the selector takes the classes together, so that the
 * results are always those of all of them.
 */
public final class ReportOwners {

    private final Map<String, ? extends Set<String>> tests;
    /** Class name with dots to the test classes that have it as a container. */
    private final Map<String, SortedSet<String>> runners = new HashMap<>();

    /**
     * @param graph of the commit that ran
     * @param tests test task to the test classes that it ran, or that it can have run
     */
    public ReportOwners(DependencyGraph graph, Map<String, ? extends Set<String>> tests) {
        this.tests = tests;
        for (Edge edge : graph.edges().tailSet(new Edge(NodeIds.TEST, "", ""))) {
            if (!edge.source().startsWith(NodeIds.TEST)) {
                break;
            }
            if (edge.kind().equals(EdgeKinds.TEST) && edge.target().startsWith(NodeIds.CLASS)) {
                runners.computeIfAbsent(edge.target().substring(NodeIds.CLASS.length()).replace('/', '.'),
                        key -> new TreeSet<>()).add(edge.source().substring(NodeIds.TEST.length()));
            }
        }
    }

    /**
     * The part of the name before the first {@code $}. The reports do not tell a nested class from a top-level class
     * with a dollar sign in its name; the latter is reported under a name that no recording knows, which fails closed.
     */
    public static String topLevel(String className) {
        int nested = className.indexOf('$', className.lastIndexOf('.') + 2);
        return nested < 0 ? className : className.substring(0, nested);
    }

    /**
     * @return the test classes of the task that run the reported class. For a class that the graph does not know as a
     *         container of a test of the task, its top-level class: another test engine may run it
     */
    public SortedSet<String> of(String task, String reportedClass) {
        String topLevel = topLevel(reportedClass);
        SortedSet<String> owners = new TreeSet<>();
        if (!topLevel.equals(reportedClass)) {
            owners.addAll(runners.getOrDefault(reportedClass, Collections.emptySortedSet()));
            owners.retainAll(tests.containsKey(task) ? tests.get(task) : Set.of());
        }
        if (owners.isEmpty()) {
            owners.add(topLevel);
        }
        return owners;
    }

    /**
     * @return the test classes that have the class as a container, whatever task they belong to; empty for a class
     *         that is no container
     */
    public SortedSet<String> heirs(String reportedClass) {
        return Collections.unmodifiableSortedSet(runners.getOrDefault(reportedClass, Collections.emptySortedSet()));
    }

    /** @return the nested classes that several of the test classes run, in whatever tasks, with these test classes */
    public SortedMap<String, SortedSet<String>> shared() {
        Set<String> all = new HashSet<>();
        tests.values().forEach(all::addAll);
        SortedMap<String, SortedSet<String>> shared = new TreeMap<>();
        runners.forEach((container, heirs) -> {
            SortedSet<String> known = new TreeSet<>(heirs);
            known.retainAll(all);
            if (known.size() > 1) {
                shared.put(container, known);
            }
        });
        return shared;
    }
}
