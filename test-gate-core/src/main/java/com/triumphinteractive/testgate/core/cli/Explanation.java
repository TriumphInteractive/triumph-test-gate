package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.ReverseClosure;
import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import com.triumphinteractive.testgate.core.selection.RecordedUse;
import com.triumphinteractive.testgate.core.selection.RecordedWalk;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/** Prints shortest paths between a file and the tests that depend on it. */
final class Explanation {

    private static final String UNDECIDED = " depends on a library, so it may contain no test. It is selected like a test.";

    private static final String COMPILES = " compiled another version of a class of the project in the recording, or "
            + "ran one. What that version depends on is not known, so the test runs each time.";

    private static final String SETTING = " (with policy.bodyChanges = 'recorded')";

    private final List<DependencyGraph> graphs = new ArrayList<>();
    private final ImpactGraph impact;
    private final Set<String> undecided;
    /** {@code null} without a baseline. */
    private final RecordedUse recording;
    private final RecordedWalk recordedWalk;
    private final Set<String> compilingTests;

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
        compilingTests = coverage == null ? Set.of() : coverage.compilingTests();
        impact = new ImpactGraph(graphs, coverage);
        recording = coverage == null ? null : new RecordedUse(coverage, graphs);
        recordedWalk = coverage == null ? null
                : new RecordedWalk(impact, recording, coverage, graphs);
    }

    void print(String file, String test, Consumer<String> out) {
        if (test != null && undecided.contains(test)) {
            out.accept(test + UNDECIDED);
        }
        if (test != null && compilingTests.contains(test)) {
            out.accept(test + COMPILES);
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
            out.accept(test + " depends on " + Summary.number(files.size(), "file"));
            files.forEach(path -> out.accept("  " + path));
            if (impact.dependenciesOf(NodeIds.testNode(test)).contains(NodeIds.PROJECT_CLASSES)) {
                out.accept(test + " also reads the classes of the project, so every changed class and every "
                        + "changed source file of a class selects it.");
            }
            return;
        }
        String path = file.replace('\\', '/');
        String fileNode = NodeIds.fileNode(path);
        Set<String> starts = new TreeSet<>(Set.of(fileNode));
        Set<String> types = new TreeSet<>();
        for (DependencyGraph graph : graphs) {
            graph.classes().values().stream().filter(info -> path.equals(info.sourceFile()))
                    .map(ClassInfo::name).forEach(name -> {
                        starts.add(NodeIds.classNode(name));
                        types.add(ImpactGraph.topLevel(name));
                    });
        }
        // As the selector does it: a class that reads class files sees every change of a source file of a class.
        if (graphs.stream().anyMatch(graph -> ImpactGraph.sources(graph).contains(path))) {
            starts.add(NodeIds.PROJECT_CLASSES);
        }
        String page = recording == null ? null : recording.pageOf(fileNode);
        ReverseClosure.Reached walk = impact.withOwners(starts);
        // What every other change reaches.
        SortedMap<String, RecordedWalk.Found> reached = null;
        ReverseClosure.Reached readsClasses = impact.withOwners(starts.contains(NodeIds.PROJECT_CLASSES)
                ? Set.of(NodeIds.PROJECT_CLASSES) : Set.of());
        if (recordedWalk != null) {
            Set<String> changed = new TreeSet<>(starts);
            changed.remove(NodeIds.PROJECT_CLASSES);
            reached = recordedWalk.fromStructure(changed);
        }
        // What a change of method bodies alone reaches even if the recording decides about the classes.
        starts.removeIf(start -> start.startsWith(NodeIds.CLASS) || page != null && start.equals(fileNode));
        if (page != null) {
            types.add(page);
        }
        String change = page == null ? "A change of method bodies alone"
                : "A change of the page that leaves its references alone";
        ReverseClosure.Reached withoutBodies = impact.withOwners(starts);
        boolean recordingDecides = !types.isEmpty() && recording != null && types.stream().allMatch(recording::seen);
        if (test != null) {
            String node = NodeIds.testNode(test);
            out.accept(walk.contains(node) ? pathFrom(fileNode, walk, node)
                    : "No path from " + path + " to " + test);
            if (recordingDecides && walk.contains(node) && !withoutBodies.contains(node)
                    && whySelected(test, types, fileNode, page) == null) {
                out.accept(test + (page == null ? " did not run " + String.join(" or ", types)
                        : " did not render " + path) + " in the recording and does not refer to it itself. So a"
                        + change.substring(1) + " does not select it by this path" + SETTING + ".");
            }
            if (reached != null && walk.contains(node) && !readsClasses.contains(node)
                    && whyReached(test, reached) == null) {
                out.accept(test + " ran nothing in the recording that depends on " + path + ". So unless a "
                        + "rule asks for all tests of its task, no change of it selects it by this path" + SETTING
                        + ".");
            }
            return;
        }
        List<String> tests = walk.nodes().stream().filter(node -> node.startsWith(NodeIds.TEST)).toList();
        out.accept(path + " can affect " + Summary.number(tests.size(), "test class"));
        tests.forEach(node -> out.accept("  " + pathFrom(fileNode, walk, node)));
        if (recordingDecides) {
            List<String> chosen = new ArrayList<>();
            for (String node : tests) {
                String name = node.substring(NodeIds.TEST.length());
                String why = withoutBodies.contains(node) ? name + " reaches the file itself."
                        : whySelected(name, types, fileNode, page);
                if (why != null) {
                    chosen.add(why);
                }
            }
            if (chosen.size() < tests.size()) {
                out.accept(change + " selects " + chosen.size() + " of them" + SETTING
                        + (chosen.isEmpty() ? "." : ":"));
                chosen.forEach(why -> out.accept("  " + why));
            }
        }
        if (reached != null) {
            List<String> chosen = new ArrayList<>();
            for (String node : tests) {
                String name = node.substring(NodeIds.TEST.length());
                String why = readsClasses.contains(node) ? name + " reads the classes of the project."
                        : whyReached(name, reached);
                if (why != null) {
                    chosen.add(why);
                }
            }
            if (chosen.size() < tests.size()) {
                out.accept("Unless a rule asks for all tests of a task, any change selects at most " + chosen.size()
                        + " of them" + SETTING + (chosen.isEmpty() ? "." : ":"));
                chosen.forEach(why -> out.accept("  " + why));
            }
        }
        tests.stream().map(node -> node.substring(NodeIds.TEST.length())).filter(undecided::contains)
                .forEach(name -> out.accept(name + UNDECIDED));
    }

    /** Why such a change selects a test that is connected with the classes or the page, or {@code null}. */
    private String whySelected(String test, Set<String> types, String fileNode, String page) {
        for (String type : types) {
            if (recording.ran(test, type)) {
                return test + " ran " + type + " in the recording.";
            }
        }
        String gap = recording.gap(test);
        if (gap != null) {
            return test + ": " + gap + ", so every connection counts.";
        }
        for (String type : types) {
            if (test.equals(type) || recording.refers(test, type)) {
                return test + " refers to " + type + " itself.";
            }
        }
        if (recording.refers(test, fileNode)) {
            return test + " refers to the file itself.";
        }
        String reader = page == null ? null : recording.readerThatRan(test, fileNode);
        return reader == null ? null : test + " ran " + reader + " in the recording, which can read the file as text.";
    }

    /** Why the walk that ends at what ran in the recording selects a connected test, or {@code null}. */
    private String whyReached(String test, SortedMap<String, RecordedWalk.Found> reached) {
        String gap = recording.gap(test);
        if (gap != null) {
            return test + ": " + gap + ", so every connection counts.";
        }
        RecordedWalk.Found found = reached.get(test);
        if (found == null) {
            String inspector = recording.inspector(test);
            return inspector == null ? null : test + ": It uses " + inspector + ", which can look at the members of "
                    + "types without running them, so every connection counts if more than bodies changed.";
        }
        return test + ": " + (found.message() == null ? "It depends on " + found.path().getFirst() + ", which changed."
                : found.message());
    }

    /** A path that begins at the node of all classes says nothing about the file, so the file goes before it. */
    private static String pathFrom(String fileNode, ReverseClosure.Reached walk, String node) {
        List<String> path = ImpactGraph.path(walk, node);
        if (path.getFirst().equals(NodeIds.PROJECT_CLASSES)) {
            path.addFirst(fileNode);
        }
        return String.join(" -> ", path);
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
