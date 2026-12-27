package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the recording says about tests and classes. A class counts together with its nested classes, closures, and trait
 * helpers, and is named by its top-level class with dots.
 *
 * <p>If only method bodies of a class changed, a test that did not run the class does the same as in the recording: it
 * never gets to changed code. That does not hold for a test that depends on state which another test left in the JVM,
 * and the recording says nothing about code in another process that a test starts, see {@link #gap}.
 */
public final class RecordedUse {

    private final CoverageBaseline coverage;
    private final List<DependencyGraph> graphs;
    private final Map<String, Set<String>> ran = new HashMap<>();
    private final Set<String> seen = new HashSet<>();
    private final Map<String, Set<String>> references = new HashMap<>();
    private final Map<String, Set<String>> referencesOfTests = new HashMap<>();
    private final Set<String> usedByOthers = new HashSet<>();
    private final Set<String> startProcesses = new HashSet<>();

    public RecordedUse(CoverageBaseline coverage, List<DependencyGraph> graphs) {
        this.coverage = coverage;
        this.graphs = graphs;
        coverage.testCoverage().forEach((test, classes) -> {
            Set<String> names = new HashSet<>();
            classes.forEach(name -> names.add(ImpactGraph.topLevel(name)));
            ran.put(test, names);
            seen.addAll(names);
        });
        coverage.bootMethods().keySet().forEach(name -> seen.add(ImpactGraph.topLevel(name)));
        for (DependencyGraph graph : graphs) {
            for (Edge edge : graph.edges()) {
                if (!edge.source().startsWith(NodeIds.CLASS)) {
                    continue;
                }
                String source = edge.source().substring(NodeIds.CLASS.length());
                if (edge.target().startsWith(NodeIds.CLASS)) {
                    String target = edge.target().substring(NodeIds.CLASS.length());
                    String type = ImpactGraph.topLevel(target);
                    references.computeIfAbsent(source, key -> new HashSet<>()).add(type);
                    if (!type.equals(ImpactGraph.topLevel(source))) {
                        usedByOthers.add(target);
                    }
                } else if (edge.kind().equals(EdgeKinds.STARTS)) {
                    startProcesses.add(source);
                }
            }
        }
    }

    /** Whether any test or the start of a shared context ran the class. If not, the recorder may have missed it. */
    public boolean seen(String type) {
        return seen.contains(type);
    }

    /** Whether a class outside of the top-level class refers to this one, given by its internal name. */
    boolean usedByOthers(String name) {
        return usedByOthers.contains(name);
    }

    /**
     * Why the recording may not show everything that the test class runs, as the beginning of a sentence, or
     * {@code null}. Only what the test ran and its own classes count: in a large application nearly every class is
     * connected with one that can start a process.
     */
    public String gap(String test) {
        if (!complete(test)) {
            return "The recording does not show what all of its tests run";
        }
        if (startProcesses.isEmpty()) {
            return null;
        }
        Set<String> classes = new TreeSet<>(coverage.testCoverage().get(test));
        for (DependencyGraph graph : graphs) {
            classes.addAll(TestFamily.members(test, graph).keySet());
        }
        return classes.stream().filter(startProcesses::contains).findFirst()
                .map(name -> "It uses " + BootRules.dotted(name) + ", which can start another process, and the "
                        + "recording does not show what runs there").orElse(null);
    }

    /** Whether the recording ran every test of the class, in each task that has it. */
    private boolean complete(String test) {
        List<TestCounts> results = coverage.inventory().values().stream().map(tests -> tests.get(test))
                .filter(Objects::nonNull).toList();
        return ran.containsKey(test) && !results.isEmpty()
                && results.stream().allMatch(counts -> counts.skipped() == 0);
    }

    public boolean ran(String test, String type) {
        return ran.getOrDefault(test, Set.of()).contains(type);
    }

    /**
     * Whether the test class, one of its nested classes, or a base class of these refers to the class directly. Such a
     * test can read a field, which leaves no trace in the recording.
     */
    public boolean refers(String test, String type) {
        return referencesOfTests.computeIfAbsent(test, key -> {
            Set<String> names = new HashSet<>();
            for (DependencyGraph graph : graphs) {
                TestFamily.members(test, graph).keySet()
                        .forEach(member -> names.addAll(references.getOrDefault(member, Set.of())));
            }
            return names;
        }).contains(type);
    }
}
