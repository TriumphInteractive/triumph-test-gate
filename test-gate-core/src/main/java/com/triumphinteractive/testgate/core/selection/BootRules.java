package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Finds changes that can alter a shared context boot, or state that all tests of a JVM share. */
final class BootRules {

    static final String INITIALIZER_CHANGED = "INITIALIZER_CHANGED";
    private static final String STATIC_INITIALIZER = "<clinit>()V";

    private final CoverageBaseline baseline;
    private final List<DependencyGraph> graphs;
    private final FrameworkTypes frameworkTypes;
    private final Set<String> testClasses = new HashSet<>();
    private final Set<String> ranDuringRecording = new HashSet<>();
    private final Map<String, TreeSet<String>> subtypes = new HashMap<>();
    private final Map<String, TreeSet<String>> annotated = new HashMap<>();
    private final Map<String, TreeSet<String>> users = new HashMap<>();
    private final Map<String, TreeSet<String>> namedBy = new HashMap<>();

    BootRules(CoverageBaseline baseline, DependencyGraph base, DependencyGraph head) {
        this.baseline = baseline;
        this.graphs = List.of(base, head);
        boolean hasBoot = !baseline.bootMethods().isEmpty() || !baseline.contextTests().isEmpty();
        frameworkTypes = new FrameworkTypes(List.of(base.classes(), head.classes()), hasBoot);
        baseline.testCoverage().values().forEach(ranDuringRecording::addAll);
        ranDuringRecording.addAll(baseline.bootMethods().keySet());
        for (DependencyGraph graph : graphs) {
            graph.tests().values().forEach(testClasses::addAll);
            for (ClassInfo info : graph.classes().values()) {
                info.supertypes().forEach(type -> add(subtypes, type, info.name()));
                info.annotations().forEach(type -> add(annotated, type, info.name()));
            }
            for (Edge edge : graph.edges()) {
                if (edge.source().startsWith(NodeIds.CLASS) && edge.target().startsWith(NodeIds.CLASS)) {
                    add(edge.kind().equals("name") ? namedBy : users, edge.target().substring(NodeIds.CLASS.length()),
                            edge.source().substring(NodeIds.CLASS.length()));
                }
            }
        }
    }

    List<Reason> check(ChangedClass changed) {
        List<Reason> reasons = new ArrayList<>();
        bootMethodChanged(changed, reasons);
        if (changed.shapeChanged()) {
            bootShapeChanged(changed, reasons);
            frameworkClassChanged(changed, reasons);
        }
        discoverableClass(changed, reasons);
        initializerChanged(changed, reasons);
        return reasons;
    }

    /** Views and other files that are not classes. */
    List<Reason> check(DependencyWalk fromFiles) {
        SortedMap<String, Reason> reasons = new TreeMap<>();
        for (String node : fromFiles.reached()) {
            if (!node.startsWith(NodeIds.CLASS)) {
                continue;
            }
            String name = node.substring(NodeIds.CLASS.length());
            if (isBoot(name) && (isView(name) || baseline.bootMethods().get(name).stream()
                    .anyMatch(method -> !method.startsWith("<init>") && !method.startsWith("<clinit>"))
                    || baseline.bootMethods().get(name).isEmpty())) {
                reasons.put(name, new Reason("BOOT_VIEW_CHANGED", node,
                        dotted(name) + " depends on a changed file and ran while a shared context booted.",
                        fromFiles.path(node)));
            }
        }
        return List.copyOf(reasons.values());
    }

    private void bootMethodChanged(ChangedClass changed, List<Reason> reasons) {
        SortedSet<String> methods = baseline.bootMethods().get(changed.name());
        if (methods == null) {
            return;
        }
        if (methods.isEmpty() || methods.contains(CoverageBaseline.ALL_METHODS)) {
            reasons.add(reason("BOOT_METHOD_CHANGED", changed, dotted(changed.name())
                    + " ran while a shared context booted, and it is unknown which of its methods did.", null));
            return;
        }
        for (String method : methods) {
            if (!changed.sameBody(method)) {
                reasons.add(reason("BOOT_METHOD_CHANGED", changed, dotted(changed.name()) + "." + method
                        + " ran while a shared context booted and is different now.", null));
                return;
            }
        }
    }

    private void bootShapeChanged(ChangedClass changed, List<Reason> reasons) {
        DependencyWalk below = new DependencyWalk(subtypes, List.of(changed.name()));
        for (String name : below.reached()) {
            if (isBoot(name)) {
                reasons.add(reason("BOOT_SHAPE_CHANGED", changed, "The members, hierarchy, or annotations of "
                        + dotted(changed.name()) + " changed, and " + dotted(name)
                        + " ran while a shared context booted.", below.path(name)));
                return;
            }
        }
        if (!changed.interfaceType()) {
            return;
        }
        // An annotation also takes effect through the annotations that it is put on.
        DependencyWalk composed = new DependencyWalk(annotated, List.of(changed.name()));
        for (String type : composed.reached()) {
            Set<String> direct = new TreeSet<>(users.getOrDefault(type, new TreeSet<>()));
            direct.addAll(annotated.getOrDefault(type, new TreeSet<>()));
            for (String user : direct) {
                if (isBoot(user)) {
                    List<String> path = new ArrayList<>(composed.path(type));
                    path.add(user);
                    reasons.add(reason("BOOT_SHAPE_CHANGED", changed, dotted(changed.name()) + " changed, and "
                            + dotted(user) + ", which uses it, ran while a shared context booted.", path));
                    return;
                }
            }
        }
    }

    private void frameworkClassChanged(ChangedClass changed, List<Reason> reasons) {
        String type = frameworkTypes.visibleThrough(changed,
                testClasses.contains(ImpactGraph.topLevel(changed.name())));
        if (type != null) {
            reasons.add(reason("FRAMEWORK_CLASS_CHANGED", changed, dotted(changed.name())
                    + " was added, was deleted, or changed its shape, and frameworks can see it through "
                    + dotted(type) + ".", null));
        }
    }

    private void discoverableClass(ChangedClass changed, List<Reason> reasons) {
        if (!changed.addedOrDeleted() || changed.testClass()) {
            return;
        }
        String verb = changed.base() == null ? " was added" : " was deleted";
        String name = changed.name();
        SortedSet<String> naming = namedBy.get(name);
        if (naming != null) {
            reasons.add(reason("DISCOVERABLE_CLASS", changed, dotted(name) + verb + ", and "
                    + dotted(naming.first()) + " has its name in a string.", List.of(name, naming.first())));
        } else if (users.getOrDefault(name, new TreeSet<>()).stream()
                .allMatch(user -> user.equals(name) || user.startsWith(name + "$"))) {
            reasons.add(reason("DISCOVERABLE_CLASS", changed, dotted(name) + verb
                    + ", and no class refers to it: it can only be found by discovery.", null));
        }
    }

    private void initializerChanged(ChangedClass changed, List<Reason> reasons) {
        String name = changed.name();
        boolean ran = baseline.initialized().contains(name) && !changed.sameBody(STATIC_INITIALIZER);
        boolean isNew = !changed.addedOrDeleted() && ranDuringRecording.contains(name)
                && !changed.base().methodDigests().containsKey(STATIC_INITIALIZER)
                && changed.head().methodDigests().containsKey(STATIC_INITIALIZER);
        if (ran || isNew) {
            reasons.add(reason(INITIALIZER_CHANGED, changed, "The static initializer of " + dotted(name)
                    + " changed. It runs once per JVM, so any test can depend on it.", null));
        }
    }

    private boolean isBoot(String name) {
        return baseline.bootMethods().containsKey(name);
    }

    private boolean isView(String name) {
        if (name.substring(name.lastIndexOf('/') + 1).startsWith("gsp_")) {
            return true;
        }
        return graphs.stream().map(graph -> graph.classes().get(name))
                .anyMatch(info -> info != null && info.sourceFile() != null
                        && !ImpactGraph.isJvmSource(info.sourceFile()));
    }

    /** @param classes path of internal names, or {@code null} for the class alone */
    private static Reason reason(String code, ChangedClass changed, String message, List<String> classes) {
        List<String> path = new ArrayList<>();
        changed.sources().stream().findFirst().map(NodeIds::fileNode).ifPresent(path::add);
        (classes == null ? List.of(changed.name()) : classes).forEach(name -> path.add(NodeIds.classNode(name)));
        return new Reason(code, NodeIds.classNode(changed.name()), message, List.copyOf(path));
    }

    static String dotted(String internalName) {
        return internalName.replace('/', '.');
    }

    private static void add(Map<String, TreeSet<String>> map, String key, String value) {
        map.computeIfAbsent(key, unused -> new TreeSet<>()).add(value);
    }
}
