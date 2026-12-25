package com.triumphinteractive.testgate.core.coverage;

import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The test classes that the results of a reported class count for.
 *
 * <p>A report names a test by the class that declares it. For a nested class that is its own name, such as
 * {@code p.Base$Cases}, also if a test class runs it because it inherits it from {@code p.Base}. JUnit runs such a
 * class once for every test class that inherits it, and nothing in a report says for which one: Gradle 9.9.4 writes a
 * file for each run ({@code TEST-p.Base$Cases-1.xml}), Gradle 9.0.0 one file with all of them.
 *
 * <p>The graph knows which test classes can run a nested class: discovery records a {@code test} edge to every
 * container that it visits. Which of them ran in a task is known from outside: a recording names them in its shards,
 * and a checked run has the classes that were selected. The results of a nested class count for each of these. With
 * one such class they are its results. With several, they are evidence for all of them together: each has the sum, a
 * baseline and a run are compared sum by sum, and the selector takes these classes together, so that a sum is always
 * that of the same classes.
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

    /** @return the nested classes that several test classes of the task run, with these test classes */
    public SortedMap<String, SortedSet<String>> shared(String task) {
        SortedMap<String, SortedSet<String>> shared = new TreeMap<>();
        runners.keySet().forEach(container -> {
            SortedSet<String> owners = of(task, container);
            if (owners.size() > 1) {
                shared.put(container, owners);
            }
        });
        return shared;
    }
}
