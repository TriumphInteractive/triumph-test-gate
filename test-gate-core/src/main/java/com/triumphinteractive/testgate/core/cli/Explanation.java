package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.ReverseClosure;
import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Prints shortest paths between a file and the tests that depend on it. */
final class Explanation {

    private static final String UNDECIDED = " depends on a library, so it may contain no test. It is selected like a test.";

    private final List<DependencyGraph> graphs = new ArrayList<>();
    private final ImpactGraph impact;
    private final Set<String> undecided;

    Explanation(DependencyGraph head, BaselineFiles.Loaded baseline) {
        graphs.add(head);
        CoverageBaseline coverage = baseline.coverage();
        undecided = new TreeSet<>(head.undecidedTests());
        if (coverage != null) {
            coverage.inventory().values().forEach(tests -> undecided.removeAll(tests.keySet()));
        }
        if (coverage != null) {
            graphs.add(baseline.graph());
        }
        impact = new ImpactGraph(graphs, coverage);
    }

    void print(String file, String test, PrintStream out) {
        if (test != null && undecided.contains(test)) {
            out.println(test + UNDECIDED);
        }
        if (file == null) {
            Set<String> files = new TreeSet<>();
            for (String node : impact.dependenciesOf(NodeIds.testNode(test))) {
                if (node.startsWith(NodeIds.FILE)) {
                    files.add(node.substring(NodeIds.FILE.length()));
                } else if (node.startsWith(NodeIds.CLASS)) {
                    files.addAll(sources(node.substring(NodeIds.CLASS.length())));
                }
            }
            out.println(test + " depends on " + Summary.number(files.size(), "file"));
            files.forEach(path -> out.println("  " + path));
            return;
        }
        String path = file.replace('\\', '/');
        Set<String> starts = new TreeSet<>(Set.of(NodeIds.fileNode(path)));
        for (DependencyGraph graph : graphs) {
            graph.classes().values().stream().filter(info -> path.equals(info.sourceFile()))
                    .map(ClassInfo::name).map(NodeIds::classNode).forEach(starts::add);
        }
        ReverseClosure.Reached walk = impact.withOwners(starts);
        if (test != null) {
            String node = NodeIds.testNode(test);
            out.println(walk.contains(node) ? String.join(" -> ", ImpactGraph.path(walk, node))
                    : "No path from " + path + " to " + test);
            return;
        }
        List<String> tests = walk.nodes().stream().filter(node -> node.startsWith(NodeIds.TEST)).toList();
        out.println(path + " can affect " + Summary.number(tests.size(), "test class"));
        tests.forEach(node -> out.println("  " + String.join(" -> ", ImpactGraph.path(walk, node))));
        tests.stream().map(node -> node.substring(NodeIds.TEST.length())).filter(undecided::contains)
                .forEach(name -> out.println(name + UNDECIDED));
    }

    private Set<String> sources(String className) {
        Set<String> result = new TreeSet<>();
        for (DependencyGraph graph : graphs) {
            ClassInfo info = graph.classes().get(className);
            if (info != null && info.sourceFile() != null) {
                result.add(info.sourceFile());
            }
        }
        return result;
    }
}
