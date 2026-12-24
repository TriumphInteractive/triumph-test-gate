package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.selection.DependencyWalk;
import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Prints shortest paths between a file and the tests that depend on it. */
final class Explanation {

    private final List<DependencyGraph> graphs = new ArrayList<>();
    private final ImpactGraph impact;

    Explanation(DependencyGraph head, BaselineFiles.Loaded baseline) {
        graphs.add(head);
        CoverageBaseline coverage = baseline.coverage();
        if (coverage != null) {
            graphs.add(baseline.graph().graph());
        }
        impact = new ImpactGraph(graphs, coverage);
    }

    void print(String file, String test, PrintStream out) {
        if (file == null) {
            DependencyWalk walk = impact.dependenciesOf(NodeIds.testNode(test));
            Set<String> files = new TreeSet<>();
            for (String node : walk.reached()) {
                if (node.startsWith(NodeIds.FILE)) {
                    files.add(node.substring(NodeIds.FILE.length()));
                } else if (node.startsWith(NodeIds.CLASS)) {
                    files.addAll(sources(node.substring(NodeIds.CLASS.length())));
                }
            }
            out.println(test + " depends on " + files.size() + " files");
            files.forEach(path -> out.println("  " + path));
            return;
        }
        String path = file.replace('\\', '/');
        Set<String> starts = new TreeSet<>(Set.of(NodeIds.fileNode(path)));
        for (DependencyGraph graph : graphs) {
            graph.classes().values().stream().filter(info -> path.equals(info.sourceFile()))
                    .map(ClassInfo::name).map(NodeIds::classNode).forEach(starts::add);
        }
        DependencyWalk walk = impact.withOwners(starts);
        if (test != null) {
            String node = NodeIds.testNode(test);
            out.println(walk.reaches(node) ? String.join(" -> ", walk.path(node))
                    : "No path from " + path + " to " + test);
            return;
        }
        List<String> tests = walk.reached().stream().filter(node -> node.startsWith(NodeIds.TEST)).sorted().toList();
        out.println(path + " can affect " + tests.size() + " test classes");
        tests.forEach(node -> out.println("  " + String.join(" -> ", walk.path(node))));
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
