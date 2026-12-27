package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The walk from a change that ends where the recording can take over. A test does the same as in the recording until it
 * runs something that touches the change: the changed code itself, or something with an edge to it. If the recorder saw
 * that run at all, each test that gets there has it in its recording. So the walk goes no further from there and takes
 * the tests that ran it. Through everything without a trace it goes on.
 *
 * <p>It answers only for tests with a complete recording, see {@link RecordedUse#gap}, and says nothing about the start
 * of a shared context, which {@link BootRules} checks.
 */
public final class RecordedWalk {

    /** Its classes always have an initializer, for the logger that the compiler adds. */
    private static final String ARTEFACT = "grails/artefact/Artefact";

    private final ImpactGraph graph;
    private final RecordedUse recording;
    private final CoverageBaseline baseline;
    private final List<DependencyGraph> graphs;
    /** From a type to the classes that inherit from it or carry it as an annotation, and from a package to its classes. */
    private final Map<String, Set<String>> heirs = new HashMap<>();

    /** From a top-level class to all classes of it. */
    private final Map<String, Set<String>> members = new HashMap<>();

    // One walk.
    private final Map<String, Edge> steps = new HashMap<>();
    private final Set<String> queued = new HashSet<>();
    private final SortedMap<String, Found> found = new TreeMap<>();
    private final Set<String> changed = new HashSet<>();
    private final Set<String> changedUnits = new HashSet<>();
    private boolean structural;
    private SortedSet<String> following = new TreeSet<>();

    private Set<String> stateOf = Set.of();
    private Set<String> witnesses = Set.of();

    /**
     * How the walk got to a test.
     *
     * @param path    nodes from the change to the test
     * @param message what the test did, or {@code null} if the path of edges says it
     */
    public record Found(List<String> path, String message) {
    }

    public RecordedWalk(ImpactGraph graph, RecordedUse recording, CoverageBaseline baseline,
            List<DependencyGraph> graphs) {
        this.graph = graph;
        this.recording = recording;
        this.baseline = baseline;
        this.graphs = graphs;
        for (DependencyGraph each : graphs) {
            for (ClassInfo info : each.classes().values()) {
                info.supertypes().forEach(type -> heirs.computeIfAbsent(type, key -> new HashSet<>()).add(info.name()));
                info.annotations().forEach(type ->
                        heirs.computeIfAbsent(type, key -> new HashSet<>()).add(info.name()));
                heirs.computeIfAbsent(info.name().substring(0, info.name().lastIndexOf('/') + 1) + "package-info",
                        key -> new HashSet<>()).add(info.name());
                members.computeIfAbsent(ImpactGraph.topLevel(info.name()), key -> new HashSet<>()).add(info.name());
            }
        }
    }

    /**
     * Makes the walk also look for static state that a changed class went into over any number of steps. A test can use
     * such a value without running any of the code that made it. Without this, the walk sees only a class with a static
     * initializer that refers to the change itself or gets there without a trace.
     *
     * @param types     names of the changed top-level classes for which that counts
     * @param witnesses tests that show which initializers can have used a change: one that ran the change, the class with
     *                  the initializer, and everything between them
     */
    void followState(Set<String> types, Set<String> witnesses) {
        stateOf = types;
        this.witnesses = witnesses;
    }

    /** The tests that changed method bodies or the changed text of a file can reach. */
    public SortedMap<String, Found> fromBodies(Collection<String> starts) {
        return from(starts, false);
    }

    /**
     * The tests that every other change can reach: another shape, and what is new or gone. A class that inherits from
     * such a class or is annotated with it can change its behavior without a difference in its own code. Code can also
     * see such a change without running anything of the class, for example with the list of the permitted subclasses of
     * a type, so the walk ends in fewer places.
     */
    public SortedMap<String, Found> fromStructure(Collection<String> starts) {
        return from(starts, true);
    }

    private SortedMap<String, Found> from(Collection<String> starts, boolean structural) {
        this.structural = structural;
        steps.clear();
        queued.clear();
        found.clear();
        changed.clear();
        changedUnits.clear();
        changed.addAll(starts);
        if (structural) {
            addRelated(starts);
        }
        for (String start : starts) {
            if (start.startsWith(NodeIds.FILE)) {
                changedUnits.addAll(recording.holdersOf(start));
            }
            steps.put(start, null);
        }
        queued.addAll(starts);
        walk(starts);
        following = new TreeSet<>();
        for (String node : withStateOf(starts)) {
            String unit = unitOf(node);
            takeTestsThatRan(unit, node);
            takeContextTestsIfAtBoot(node);
            followUsersOfState(node, unit);
        }
        walk(following);
        return new TreeMap<>(found);
    }

    private void walk(Collection<String> first) {
        SortedSet<String> level = new TreeSet<>(first);
        while (!level.isEmpty()) {
            following = new TreeSet<>();
            level.forEach(this::visit);
            level = following;
        }
    }

    /** The classes with a static initializer that can have used one of the changed classes, see {@link #followState}. */
    private SortedSet<String> withStateOf(Collection<String> starts) {
        List<String> roots = starts.stream().filter(node -> node.startsWith(NodeIds.CLASS)
                && stateOf.contains(unitOf(node))).toList();
        SortedSet<String> result = new TreeSet<>();
        for (String test : roots.isEmpty() ? Set.<String>of() : witnesses) {
            SortedSet<String> ran = baseline.testCoverage().getOrDefault(test, new TreeSet<>());
            Map<String, Edge> trail = new HashMap<>();
            Deque<String> open = new ArrayDeque<>();
            for (String root : roots) {
                if (canHaveCarried(root, null, ran)) {
                    trail.put(root, null);
                    open.add(root);
                }
            }
            while (!open.isEmpty()) {
                String node = open.remove();
                if (trail.get(node) != null && keepsState(node)) {
                    result.add(node);
                    addSteps(node, trail);
                }
                for (Edge edge : graph.dependents(node)) {
                    if (!trail.containsKey(edge.source()) && canHaveCarried(edge.source(), node, ran)) {
                        trail.put(edge.source(), edge);
                        open.add(edge.source());
                    }
                }
            }
        }
        return result;
    }

    private void addSteps(String node, Map<String, Edge> trail) {
        for (String at = node; !steps.containsKey(at); at = trail.get(at).target()) {
            steps.put(at, trail.get(at));
        }
    }

    /**
     * An interface leaves no trace, so it is always a possible step. So is a class after one that it inherits from: a
     * static method can be called through it, which runs nothing of it.
     *
     * @param from the step before, or {@code null}
     */
    private boolean canHaveCarried(String node, String from, Set<String> ran) {
        if (!node.startsWith(NodeIds.CLASS)) {
            return !node.startsWith(NodeIds.TEST);
        }
        String name = node.substring(NodeIds.CLASS.length());
        return ran.contains(name) || infos(name).stream().anyMatch(info -> info.interfaceType()
                || from != null && from.startsWith(NodeIds.CLASS)
                        && info.supertypes().contains(from.substring(NodeIds.CLASS.length())));
    }

    /**
     * Adds everything that inherits from these classes or carries them, over any number of steps. Code that names only a
     * nested class can ask it for the class around it, and the other way round, so each class counts with its unit.
     */
    private void addRelated(Collection<String> classNodes) {
        Set<String> related = new HashSet<>();
        Deque<String> open = new ArrayDeque<>();
        classNodes.stream().filter(node -> node.startsWith(NodeIds.CLASS))
                .forEach(node -> open.add(node.substring(NodeIds.CLASS.length())));
        while (!open.isEmpty()) {
            String name = open.remove();
            if (related.add(name)) {
                open.addAll(heirs.getOrDefault(name, Set.of()));
                open.addAll(members.getOrDefault(ImpactGraph.topLevel(name), Set.of()));
            }
        }
        related.forEach(name -> changed.add(NodeIds.classNode(name)));
    }

    private void visit(String node) {
        if (node.startsWith(NodeIds.TEST)) {
            found.putIfAbsent(node.substring(NodeIds.TEST.length()), new Found(pathTo(node), null));
            return;
        }
        boolean isClass = node.startsWith(NodeIds.CLASS);
        String unit = tracedUnit(node);
        if (unit == null && isClass) {
            // The class itself has no trace, but a test that ran the class around it is a candidate all the same.
            takeTestsThatRan(unitOf(node), node);
        } else if (unit != null) {
            takeTestsThatRan(unit, node);
        }
        // The boot rules check changed bodies and files, and the classes that hold or read a changed file. Of a unit with
        // another shape they check each class for itself, but the change can matter to a class around or in it.
        if (isClass ? !changedUnits.contains(unitOf(node)) && (structural || steps.get(node) != null)
                : steps.get(node) != null) {
            takeContextTestsIfAtBoot(node);
        }
        if (unit != null && !isChanged(node)) {
            stop(node, unit);
            return;
        }
        for (Edge edge : graph.dependents(node)) {
            if (!isClass || !edge.source().startsWith(NodeIds.DISPATCH) || !everyHolderIsKnown(node)) {
                follow(edge);
            }
        }
    }

    private void follow(Edge edge) {
        if (queued.add(edge.source())) {
            if (!steps.containsKey(edge.source())) {
                steps.put(edge.source(), edge);
            }
            following.add(edge.source());
        }
    }

    private boolean isChanged(String node) {
        return changed.contains(node) || node.startsWith(NodeIds.CLASS) && changedUnits.contains(unitOf(node));
    }

    /**
     * The unit of a class or page that the recorder saw run, so that each test that uses it has it in its recording.
     * Only a trace of the class itself counts, and no trace of an interface: its abstract methods, its constants, and
     * its annotations leave none, whatever its other methods do. Records and enums are read by reflection a lot.
     */
    private String tracedUnit(String node) {
        if (node.startsWith(NodeIds.FILE)) {
            return recording.renderedPage(node);
        }
        if (!node.startsWith(NodeIds.CLASS)) {
            return null;
        }
        String name = node.substring(NodeIds.CLASS.length());
        return recording.hasTrace(name) && infos(name).stream().noneMatch(info -> info.interfaceType()
                || structural && (info.supertypes().contains("java/lang/Record")
                        || info.supertypes().contains("java/lang/Enum")))
                ? ImpactGraph.topLevel(name) : null;
    }

    /**
     * Whoever has an object of the class ran its constructor, so a test that only calls a method of a supertype needs no
     * edge to the class. That fails for an object that a shared context made, and for a class that was only looked at.
     */
    private boolean everyHolderIsKnown(String node) {
        String name = node.substring(NodeIds.CLASS.length());
        return !structural && tracedUnit(node) != null
                && !BootRules.ranAtBoot(baseline, ImpactGraph.topLevel(name));
    }

    private void stop(String node, String unit) {
        String name = node.startsWith(NodeIds.FILE) ? NodeIds.describe(node) : unit;
        List<Edge> dependents = graph.dependents(node);
        for (Edge edge : dependents) {
            if (edge.source().startsWith(NodeIds.TEST)) {
                follow(edge);
            }
        }
        // A mock of the class runs nothing of it, and neither does a class literal or the read of a field.
        for (String test : recording.testsReferringTo(unit)) {
            take(test, node, "It refers to " + name + " itself, which depends on ", false);
        }
        if (keepsState(node)) {
            followUsersOfState(node, name);
        }
    }

    /** Another test may have run the initializer, and the read of a static field leaves no trace. */
    private void followUsersOfState(String node, String name) {
        for (Edge edge : graph.dependents(node)) {
            String user = edge.source();
            if (!user.startsWith(NodeIds.CLASS) && !user.startsWith(NodeIds.FILE)) {
                continue;
            }
            String userUnit = tracedUnit(user);
            if (userUnit == null) {
                follow(edge);
                continue;
            }
            String why = " refers to " + name + ", which has a static initializer and depends on ";
            for (String test : recording.testsThatRan(userUnit)) {
                take(test, node, "It ran " + userUnit + " in the recording. That" + why, false);
            }
            if (BootRules.ranAtBoot(baseline, userUnit)) {
                for (String test : baseline.contextTests()) {
                    take(test, node, "It uses a shared context, and " + userUnit + " ran at its start. That" + why, false);
                }
            }
        }
    }

    private boolean keepsState(String node) {
        return node.startsWith(NodeIds.CLASS) && infos(node.substring(NodeIds.CLASS.length())).stream().anyMatch(info -> {
            String digest = info.methodDigests().get(ChangedClass.STATIC_INITIALIZER);
            return digest != null && !digest.equals(ClassInfo.GENERATED_BODY) && !info.annotations().contains(ARTEFACT);
        });
    }

    private void takeTestsThatRan(String unit, String node) {
        boolean page = node.startsWith(NodeIds.FILE);
        String did = page ? "It rendered " + NodeIds.describe(node) + " in the recording" : "It ran " + unit
                + " in the recording";
        String start = pathTo(node).getFirst();
        boolean itself = start.equals(node) || start.startsWith(NodeIds.CLASS) && unitOf(start).equals(unit);
        for (String test : recording.testsThatRan(unit)) {
            take(test, node, did + (itself ? ", and " : ", which depends on "), itself);
        }
    }

    /** This also counts for a class that never ends the walk, such as an interface of which a static method ran. */
    private void takeContextTestsIfAtBoot(String node) {
        String name;
        boolean atBoot;
        if (node.startsWith(NodeIds.CLASS)) {
            name = unitOf(node);
            atBoot = recording.hasTrace(node.substring(NodeIds.CLASS.length())) && BootRules.ranAtBoot(baseline, name);
        } else {
            String page = recording.renderedPage(node);
            name = NodeIds.describe(node);
            atBoot = page != null && BootRules.pageRanAtBoot(baseline, page);
        }
        if (atBoot) {
            for (String test : baseline.contextTests()) {
                take(test, node, "It uses a shared context. " + name + " ran at the start of one and depends on ", false);
            }
        }
    }

    /**
     * @param did    begins the message; the name of what changed follows
     * @param itself the node belongs to what changed
     */
    private void take(String test, String node, String did, boolean itself) {
        if (found.containsKey(test)) {
            return;
        }
        List<String> path = pathTo(node);
        String start = NodeIds.describe(path.getFirst());
        path.add(NodeIds.testNode(test));
        found.put(test, new Found(path, did + start + (itself ? "" : ", and " + start) + " changed."));
    }

    private List<String> pathTo(String node) {
        List<String> path = new ArrayList<>(List.of(node));
        for (Edge step = steps.get(node); step != null; step = steps.get(step.target())) {
            path.addFirst(step.target());
        }
        return path;
    }

    private List<ClassInfo> infos(String name) {
        List<ClassInfo> result = new ArrayList<>();
        for (DependencyGraph each : graphs) {
            ClassInfo info = each.classes().get(name);
            if (info != null) {
                result.add(info);
            }
        }
        return result;
    }

    private static String unitOf(String classNode) {
        return ImpactGraph.topLevel(classNode.substring(NodeIds.CLASS.length()));
    }
}
