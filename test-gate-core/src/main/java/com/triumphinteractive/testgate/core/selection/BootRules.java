package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.graph.ReverseClosure;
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
import java.util.regex.Pattern;

/** Finds changes that can alter a shared context boot, or state that all tests of a JVM share. */
final class BootRules {

    static final String INITIALIZER_CHANGED = "INITIALIZER_CHANGED";
    static final String MODULE_CHANGED = "MODULE_CHANGED";
    /** The codes of the rules that depend on what ran at boot in a task. */
    static final Set<String> OF_A_TASK = Set.of("BOOT_METHOD_CHANGED", "BOOT_SHAPE_CHANGED", "BOOT_READS_CLASSES",
            "BOOT_VIEW_CHANGED");
    private static final String SHARED = "ran while a shared context booted or helped compute a result that a "
            + "framework keeps";
    private static final Set<String> ONLY_INITIALIZED = Set.of(ChangedClass.STATIC_INITIALIZER);
    private static final String JUNIT_NESTED = "org/junit/jupiter/api/Nested";

    /**
     * Runs on every bean while it is created: constructors, plain setters, and generated Groovy methods, among them the
     * accessors of trait fields.
     */
    private static final Pattern WIRING = Pattern.compile("(<init>|<clinit>|[$]|(get|set)MetaClass\\().*"
            + "|__[$]swapInit\\(\\)V|\\w+__\\w+[$][gs]et\\(.*"
            + "|set[^a-z(][^(]*\\((\\[*[BCDFIJSZ]|\\[*L[^;]+;)\\)V");

    private final CoverageBaseline baseline;
    private final List<DependencyGraph> graphs;
    private final FrameworkTypes frameworkTypes;
    private final Set<String> testClasses = new HashSet<>();
    private final Set<String> ranDuringRecording = new HashSet<>();
    private final ReverseClosure subtypes;
    private final ReverseClosure annotated;
    private final Map<String, TreeSet<String>> users = new HashMap<>();
    private final Map<String, TreeSet<String>> references = new HashMap<>();
    private final Map<String, TreeSet<String>> namedBy = new HashMap<>();
    private final Set<String> foundByConvention = new HashSet<>();
    private final Set<String> pages;
    /** For each graph, the page classes of each GSP file node. */
    private final List<Map<String, TreeSet<String>>> pagesOfFiles = new ArrayList<>();
    private final PageReaders pageReaders;
    /** Classes that read class files. */
    private final SortedSet<String> classReaders = new TreeSet<>();
    /** What ran at boot: in all test tasks, or in one of them, see {@link #inTask}. */
    private final SortedMap<String, SortedSet<String>> boot;

    BootRules(CoverageBaseline baseline, DependencyGraph base, DependencyGraph head, LibraryAnnotations libraries) {
        this.baseline = baseline;
        this.boot = baseline.bootMethods();
        this.graphs = List.of(base, head);
        this.pages = ImpactGraph.pageClasses(graphs);
        this.pageReaders = new PageReaders(graphs);
        boolean hasBoot = !baseline.bootMethods().isEmpty() || !baseline.contextTests().isEmpty();
        frameworkTypes = new FrameworkTypes(List.of(base.classes(), head.classes()), hasBoot, libraries);
        baseline.testCoverage().values().forEach(ranDuringRecording::addAll);
        ranDuringRecording.addAll(baseline.bootMethods().keySet());
        List<Edge> supertypeEdges = new ArrayList<>();
        List<Edge> annotationEdges = new ArrayList<>();
        for (DependencyGraph graph : graphs) {
            Map<String, TreeSet<String>> pagesOfFile = new HashMap<>();
            pagesOfFiles.add(pagesOfFile);
            graph.tests().values().forEach(testClasses::addAll);
            for (ClassInfo info : graph.classes().values()) {
                info.supertypes().forEach(type -> supertypeEdges.add(new Edge(info.name(), type, "")));
                info.annotations().forEach(type -> annotationEdges.add(new Edge(info.name(), type, "")));
            }
            for (Edge edge : graph.edges()) {
                pageReaders.add(edge);
                if (edge.kind().equals(EdgeKinds.GSP_CLASS) && edge.source().startsWith(NodeIds.CLASS)) {
                    add(pagesOfFile, edge.target(), edge.source().substring(NodeIds.CLASS.length()));
                } else if (edge.kind().equals(EdgeKinds.SCANS) && edge.source().startsWith(NodeIds.CLASS)) {
                    classReaders.add(edge.source().substring(NodeIds.CLASS.length()));
                }
                if (edge.source().equals(NodeIds.GRAILS_ARTEFACTS) && edge.kind().equals(EdgeKinds.NAME)) {
                    foundByConvention.add(edge.target().substring(NodeIds.CLASS.length()));
                }
                if (edge.source().startsWith(NodeIds.CLASS) && edge.target().startsWith(NodeIds.CLASS)) {
                    String source = edge.source().substring(NodeIds.CLASS.length());
                    String target = edge.target().substring(NodeIds.CLASS.length());
                    if (edge.kind().equals(EdgeKinds.NAME)) {
                        add(namedBy, target, source);
                        continue;
                    }
                    add(users, target, source);
                    if (!edge.kind().equals(EdgeKinds.NEST) && !edge.kind().equals(EdgeKinds.PACKAGE)) {
                        add(references, target, source);
                    }
                }
            }
        }
        subtypes = new ReverseClosure(List.of(supertypeEdges), Set.of());
        annotated = new ReverseClosure(List.of(annotationEdges), Set.of());
    }

    private BootRules(BootRules all, SortedMap<String, SortedSet<String>> boot) {
        this.boot = boot;
        baseline = all.baseline;
        graphs = all.graphs;
        frameworkTypes = all.frameworkTypes;
        testClasses.addAll(all.testClasses);
        ranDuringRecording.addAll(all.ranDuringRecording);
        subtypes = all.subtypes;
        annotated = all.annotated;
        users.putAll(all.users);
        references.putAll(all.references);
        namedBy.putAll(all.namedBy);
        foundByConvention.addAll(all.foundByConvention);
        pages = all.pages;
        pagesOfFiles.addAll(all.pagesOfFiles);
        pageReaders = all.pageReaders;
        classReaders.addAll(all.classReaders);
    }

    /**
     * The same rules for the contexts of one test task, or {@code null} if the recording has nothing about the task. A
     * task has JVMs of its own, so what ran at boot only in other tasks matters to its tests like any other code.
     */
    BootRules inTask(String task) {
        SortedMap<String, SortedSet<String>> ofTask = baseline.taskBoot().get(task);
        return ofTask == null ? null : new BootRules(this, ofTask);
    }

    /** The rules of {@link #check(ChangedClass)} that ask what ran at boot, and nothing else. */
    List<Reason> checkBoot(ChangedClass changed) {
        List<Reason> reasons = new ArrayList<>();
        bootMethodChanged(changed, reasons);
        if (changed.shapeChanged()) {
            bootShapeChanged(changed, reasons);
        }
        return reasons;
    }

    List<Reason> check(ChangedClass changed) {
        if (changed.name().equals("module-info")) {
            return List.of(reason(MODULE_CHANGED, changed, "The module descriptor was added, was deleted, or changed. "
                    + "It decides what every class can access and which services it finds.", null));
        }
        List<Reason> reasons = checkBoot(changed);
        if (changed.shapeChanged()) {
            frameworkClassChanged(changed, reasons);
        }
        discoverableClass(changed, reasons);
        initializerChanged(changed, reasons);
        return reasons;
    }

    /**
     * A class that reads class files and ran at boot may have seen any class, so every change counts. The edge has no
     * method, so any method of the class at boot is enough, also a constructor.
     *
     * @param seen node of a changed class or file that such a class can see, or {@code null}
     */
    List<Reason> checkClassReaders(String seen) {
        if (seen == null) {
            return List.of();
        }
        return classReaders.stream().filter(this::isBoot).map(name -> new Reason("BOOT_READS_CLASSES",
                NodeIds.classNode(name), dotted(name) + " reads the classes of the project and "
                        + SHARED + ". " + NodeIds.describe(seen) + " changed.",
                List.of(seen, NodeIds.PROJECT_CLASSES, NodeIds.classNode(name)))).toList();
    }

    /**
     * The changed files that may have had an effect at boot. The recorder sees each page run, so a page that existed all
     * along and did not run at boot had none, whatever refers to it. Without that evidence the references decide: for
     * added, deleted, and unanalyzable pages, pages that a class with a boot method can read as text, and files of all
     * other kinds.
     */
    Set<String> mayMatterAtBoot(Set<String> fileNodes) {
        Set<String> result = new TreeSet<>(fileNodes);
        result.removeIf(this::provenUnusedAtBoot);
        return result;
    }

    private boolean provenUnusedAtBoot(String fileNode) {
        for (int i = 0; i < graphs.size(); i++) {
            Set<String> classes = pagesOfFiles.get(i).get(fileNode);
            if (classes == null
                    || graphs.get(i).unanalyzableFiles().containsKey(fileNode.substring(NodeIds.FILE.length()))
                    || classes.stream().anyMatch(page -> pageRanAtBoot(boot, page))) {
                return false;
            }
        }
        return pageReaders.usersOf(fileNode).stream().noneMatch(type -> ranAtBoot(boot, type));
    }

    /**
     * Whether the class of a page, or a class nested in it, did something at boot that can depend on the text of the
     * page. Grails initializes the class to read its static fields. Only {@code run()} writes the text.
     */
    static boolean pageRanAtBoot(CoverageBaseline baseline, String page) {
        return pageRanAtBoot(baseline.bootMethods(), page);
    }

    private static boolean pageRanAtBoot(SortedMap<String, SortedSet<String>> boot, String page) {
        String name = page.replace('.', '/');
        SortedSet<String> methods = boot.get(name);
        return methods != null && !methods.equals(ONLY_INITIALIZED) || nestedRanAtBoot(boot, name);
    }

    /** @param type name of a top-level class, which counts together with its nested classes */
    static boolean ranAtBoot(CoverageBaseline baseline, String type) {
        return ranAtBoot(baseline.bootMethods(), type);
    }

    private static boolean ranAtBoot(SortedMap<String, SortedSet<String>> boot, String type) {
        String name = type.replace('.', '/');
        return boot.containsKey(name) || nestedRanAtBoot(boot, name);
    }

    private static boolean nestedRanAtBoot(SortedMap<String, SortedSet<String>> boot, String name) {
        return !boot.subMap(name + "$", name + "%").isEmpty();
    }

    /** The first of these classes that ran at boot, or {@code null}. */
    String firstAtBoot(Set<String> nodes) {
        return nodes.stream().filter(node -> node.startsWith(NodeIds.CLASS)
                && isBoot(node.substring(NodeIds.CLASS.length()))).findFirst().orElse(null);
    }

    /** Views and other files that are not classes. */
    List<Reason> check(ReverseClosure.Reached fromFiles) {
        SortedMap<String, Reason> reasons = new TreeMap<>();
        for (String node : fromFiles.nodes()) {
            if (!node.startsWith(NodeIds.CLASS)) {
                continue;
            }
            String name = node.substring(NodeIds.CLASS.length());
            if (pages.contains(name) && !pageRanAtBoot(boot, name)) {
                continue;
            }
            if (isBoot(name) && (isView(name) || moreThanWiring(boot.get(name)))) {
                reasons.put(name, new Reason("BOOT_VIEW_CHANGED", node,
                        dotted(name) + " depends on a changed file and " + SHARED + ".",
                        ImpactGraph.path(fromFiles, node)));
            }
        }
        return List.copyOf(reasons.values());
    }

    /** Whether these boot methods of a class may have rendered something. It is unknown which ran if there are none. */
    static boolean moreThanWiring(SortedSet<String> bootMethods) {
        return bootMethods.isEmpty() || bootMethods.stream().anyMatch(method -> !WIRING.matcher(method).matches());
    }

    private void bootMethodChanged(ChangedClass changed, List<Reason> reasons) {
        SortedSet<String> methods = boot.get(changed.name());
        if (methods == null) {
            return;
        }
        if (methods.isEmpty() || methods.contains(CoverageBaseline.ALL_METHODS)) {
            reasons.add(reason("BOOT_METHOD_CHANGED", changed, dotted(changed.name())
                    + " " + SHARED + ". The recording does not identify the method.", null));
            return;
        }
        for (String method : methods) {
            if (!changed.sameBody(method)) {
                reasons.add(reason("BOOT_METHOD_CHANGED", changed, dotted(changed.name()) + "." + method
                        + " changed. It " + SHARED + ". That includes code that completes such a result later, "
                        + "as a future does.", null));
                return;
            }
        }
    }

    private void bootShapeChanged(ChangedClass changed, List<Reason> reasons) {
        ReverseClosure.Reached below = subtypes.from(List.of(changed.name()));
        for (String name : below.nodes()) {
            if (isBoot(name)) {
                reasons.add(reason("BOOT_SHAPE_CHANGED", changed, "The members, hierarchy, or annotations of "
                        + dotted(changed.name()) + " changed, and " + dotted(name)
                        + " " + SHARED + ".", ImpactGraph.path(below, name)));
                return;
            }
        }
        if (!changed.interfaceType()) {
            return;
        }
        // An annotation also takes effect through the annotations that it is put on.
        ReverseClosure.Reached composed = annotated.from(List.of(changed.name()));
        for (String type : composed.nodes()) {
            Set<String> affected = new TreeSet<>();
            if (type.equals(changed.name()) || isInterface(type)) {
                affected.addAll(users.getOrDefault(type, new TreeSet<>()));
            }
            affected.add(type);
            for (String user : affected) {
                if (isBoot(user)) {
                    List<String> path = ImpactGraph.path(composed, type);
                    if (!user.equals(type)) {
                        path.add(user);
                    }
                    reasons.add(reason("BOOT_SHAPE_CHANGED", changed, dotted(changed.name()) + " changed, and "
                            + dotted(user) + ", which uses it, " + SHARED + ".", path));
                    return;
                }
            }
        }
    }

    private void frameworkClassChanged(ChangedClass changed, List<Reason> reasons) {
        String through = frameworkTypes.visibleThrough(changed, isTestContainer(changed.name()));
        if (through != null) {
            reasons.add(reason("FRAMEWORK_CLASS_CHANGED", changed, dotted(changed.name())
                    + " was added, was deleted, or changed its shape, and frameworks can see it through "
                    + through + ".", null));
        }
    }

    /**
     * Whether the class holds tests: a test class, a class in it that JUnit runs as a part of it ({@code @Nested}), or
     * an anonymous or local class of these, which no scanner takes because it needs its outer instance. Any other class
     * inside a test, such as a static helper or a nested configuration, is a class like any other: a scanner can
     * take it.
     */
    boolean isTestContainer(String name) {
        String top = ImpactGraph.topLevel(name);
        if (!testClasses.contains(top)) {
            return false;
        }
        for (int at = name.indexOf('$', top.length()); at >= 0; at = name.indexOf('$', at + 1)) {
            int end = name.indexOf('$', at + 1);
            String nested = end < 0 ? name : name.substring(0, end);
            boolean anonymousOrLocal = at + 1 < name.length() && Character.isDigit(name.charAt(at + 1));
            if (!anonymousOrLocal && !isJUnitNested(nested)) {
                return false;
            }
        }
        return true;
    }

    /** Whether the class comes from a test source set and nothing of its top-level class ran at boot. */
    boolean isUnusedTestClass(String name) {
        boolean inTests = false;
        for (DependencyGraph graph : graphs) {
            ClassInfo info = graph.classes().get(name);
            if (info != null && (!info.testClass() || info.interfaceType())) {
                return false;
            }
            inTests |= info != null;
        }
        return inTests && !ranAtBoot(baseline, ImpactGraph.topLevel(name));
    }

    private boolean isJUnitNested(String name) {
        for (DependencyGraph graph : graphs) {
            ClassInfo info = graph.classes().get(name);
            if (info != null && info.annotations().contains(JUNIT_NESTED)) {
                return true;
            }
        }
        return false;
    }

    private void discoverableClass(ChangedClass changed, List<Reason> reasons) {
        if (!changed.addedOrDeleted()) {
            return;
        }
        String verb = changed.base() == null ? " was added" : " was deleted";
        String name = changed.name();
        SortedSet<String> naming = namedBy.get(name);
        if (naming != null) {
            reasons.add(reason("DISCOVERABLE_CLASS", changed, dotted(name) + verb + ", and "
                    + dotted(naming.first()) + " has its name in a string.", List.of(name, naming.first())));
        } else if (changed.testClass()) {
            // A named condition sees the test class path too. Ordinary test helpers need no discovery rule.
            return;
        } else if (foundByConvention.contains(name)) {
            reasons.add(reason("DISCOVERABLE_CLASS", changed, dotted(name) + verb
                    + ", and Grails finds it by convention.", null));
        } else if (references.getOrDefault(name, new TreeSet<>()).stream()
                .allMatch(user -> user.equals(name) || user.startsWith(name + "$"))) {
            reasons.add(reason("DISCOVERABLE_CLASS", changed, dotted(name) + verb
                    + ", and no class refers to it: it can only be found by discovery.", null));
        }
    }

    private void initializerChanged(ChangedClass changed, List<Reason> reasons) {
        String name = changed.name();
        boolean ran = baseline.initialized().contains(name) && !changed.sameBody(ChangedClass.STATIC_INITIALIZER)
                && !changed.lostOnlyLiterals();
        boolean isNew = ranDuringRecording.contains(name) && changed.gained(ChangedClass.STATIC_INITIALIZER);
        if (ran || isNew) {
            reasons.add(reason(INITIALIZER_CHANGED, changed, "The static initializer of " + dotted(name)
                    + " changed. It runs once per JVM, so any test can depend on it.", null));
        }
    }

    private boolean isBoot(String name) {
        return boot.containsKey(name);
    }

    private boolean isInterface(String name) {
        return graphs.stream().map(graph -> graph.classes().get(name))
                .anyMatch(info -> info != null && info.interfaceType());
    }

    private boolean isView(String name) {
        if (pages.contains(name) || name.substring(name.lastIndexOf('/') + 1).startsWith("gsp_")) {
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
