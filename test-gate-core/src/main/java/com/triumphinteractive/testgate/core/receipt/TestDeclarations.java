package com.triumphinteractive.testgate.core.receipt;

import com.triumphinteractive.testgate.core.coverage.TestCounts;
import com.triumphinteractive.testgate.core.coverage.TestOwners;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.TestDiscovery;
import com.triumphinteractive.testgate.core.selection.TestFamily;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.objectweb.asm.Type;

/** Test declarations, selectors and inheritance in one graph, either recorded or current. */
final class TestDeclarations {

    private final DependencyGraph graph;
    private final SortedSet<String> tests = new TreeSet<>();
    private final Map<String, SortedMap<String, ClassInfo>> families = new HashMap<>();
    private final Map<String, SortedMap<String, ClassInfo>> lineages = new HashMap<>();

    TestDeclarations(DependencyGraph graph) {
        this.graph = graph;
        graph.tests().values().forEach(tests::addAll);
    }

    boolean changedBeyondAbstract(String test, String reported, TestDeclarations base) {
        return changed(test, base, true) || !reported.equals(test) && changed(reported, base, false);
    }

    private boolean changed(String test, TestDeclarations base, boolean ignoreAbstract) {
        ClassInfo before = base.graph.classes().get(internal(test));
        ClassInfo now = graph.classes().get(internal(test));
        if (before == null || now == null) {
            return false;
        }
        String shape = ignoreAbstract ? now.concreteShapeDigest() : now.shapeDigest();
        return shape != null && (!before.shapeDigest().equals(shape)
                || !before.methodDigests().equals(now.methodDigests()));
    }

    boolean isAbstract(String test) {
        ClassInfo info = graph.classes().get(internal(test));
        return info != null && info.abstractType();
    }

    boolean isTest(String test) {
        return tests.contains(TestOwners.topLevel(test));
    }

    boolean isTest(String task, String test) {
        return graph.tests().getOrDefault(task, new TreeSet<>()).contains(TestOwners.topLevel(test));
    }

    boolean hasClass(String name) {
        return graph.classes().containsKey(internal(name));
    }

    SortedMap<String, ClassInfo> family(String test) {
        return families.computeIfAbsent(test, name -> TestFamily.members(name, graph));
    }

    /** The top-level owners that can run tests inherited from the class. */
    List<String> heirs(String test) {
        return tests.stream().filter(other -> family(other).keySet().stream().map(name -> name.replace('/', '.'))
                .anyMatch(type -> !isAbstract(type) && inherits(type, test)))
                .toList();
    }

    /** Whether {@code type} is a subclass of {@code ancestor}, at any depth. */
    boolean inherits(String type, String ancestor) {
        return !type.equals(ancestor) && lineage(type).containsKey(internal(ancestor));
    }

    /** Bare engine names can denote fields or methods with injected arguments. Spock has its own namespace. */
    boolean declares(String type, String name) {
        return declaredIn(type, name, ignored -> true);
    }

    boolean declaredIn(String type, String name, Predicate<String> source) {
        return lineage(type).values().stream().filter(info -> source.test(info.sourceFile()))
                .anyMatch(declaration(type, name));
    }

    boolean retains(String type, String name, TestDeclarations base) {
        return lineage(type).values().stream().anyMatch(base.declaration(type, name));
    }

    /** Resolve a recorded name in its own graph. An overload in another graph cannot stand in for it. */
    private Predicate<ClassInfo> declaration(String type, String name) {
        if (spock(type)) {
            return info -> info.spockFeatures().contains(name);
        }
        Set<String> methods = lineage(type).values().stream().flatMap(info -> info.methodDigests().keySet().stream())
                .filter(method -> matches(method, name)).map(TestDeclarations::signature)
                .collect(Collectors.toCollection(HashSet::new));
        if (methods.isEmpty()) {
            boolean field = lineage(type).values().stream().anyMatch(info -> info.fields().contains(name));
            return info -> field && info.fields().contains(name);
        }
        if (methods.contains(name + "()")) {
            methods.retainAll(Set.of(name + "()"));
        }
        return info -> info.methodDigests().keySet().stream().map(TestDeclarations::signature).anyMatch(methods::contains);
    }

    /** Changing only the return type can stop discovery without removing the method. */
    private static String signature(String method) {
        return method.substring(0, method.indexOf(')') + 1);
    }

    private boolean spock(String type) {
        return lineage(type).values().stream().anyMatch(info -> !info.spockFeatures().isEmpty()
                || info.annotations().contains("org/spockframework/runtime/model/SpecMetadata"));
    }

    /** Resolve row descriptors against bytecode before comparing counts. No display name is used. */
    SortedMap<String, SortedMap<String, TestCounts>> resolve(SortedMap<String, SortedMap<String, TestCounts>> tasks,
            TestDeclarations other) {
        SortedMap<String, SortedMap<String, TestCounts>> resolved = new TreeMap<>();
        tasks.forEach((task, tests) -> {
            SortedMap<String, TestCounts> counts = new TreeMap<>();
            tests.forEach((test, row) -> counts.put(test, new TestCounts(row.tests(), row.skipped(), row.failed(),
                    resolveMethods(row.methods(), other), resolveMethods(row.skippedMethods(), other))));
            resolved.put(task, counts);
        });
        return resolved;
    }

    private SortedMap<String, SortedMap<String, Integer>> resolveMethods(
            SortedMap<String, SortedMap<String, Integer>> methods, TestDeclarations other) {
        SortedMap<String, SortedMap<String, Integer>> result = new TreeMap<>();
        methods.forEach((type, counts) -> {
            SortedMap<String, Integer> resolved = new TreeMap<>();
            counts.forEach((name, count) -> resolved.merge(identity(type, name, other), count, Math::addExact));
            result.put(type, resolved);
        });
        return result;
    }

    private String identity(String type, String name, TestDeclarations other) {
        if (spock(type)) {
            return name;
        }
        int bracket = name.indexOf('[');
        String bare = bracket > 0 && name.endsWith("]") ? name.substring(0, bracket) : name;
        if (bare.contains("(") || !declares(type, bare)) {
            return name;
        }
        // A Vintage method and its Jupiter successor have the same identity only without overloads.
        return uniqueNoArgs(type, bare) && other.uniqueNoArgs(type, bare) ? bare + "()" : bare;
    }

    private boolean uniqueNoArgs(String type, String name) {
        return lineage(type).values().stream().noneMatch(info -> info.fields().contains(name))
                && lineage(type).values().stream().flatMap(info -> info.methodDigests().keySet().stream())
                        .filter(method -> method.startsWith(name + "(")).distinct().toList().equals(List.of(name + "()V"));
    }

    boolean inheritsLibraryTests(String type) {
        return lineage(type).values().stream().flatMap(info -> info.supertypes().stream())
                .anyMatch(parent -> !graph.classes().containsKey(parent) && TestDiscovery.canDeclareTests(parent));
    }

    /** Which concrete subclass supplied this result of a formerly concrete parent, if unambiguous. */
    String runner(String owner, String parent, String reported, String original) {
        String heir = reported.equals(original) ? soleHeir(owner, parent) : reported;
        return heir != null && !isAbstract(heir) && inherits(heir, parent)
                && (reported.equals(original) || inherits(reported, original)) ? heir : null;
    }

    private String soleHeir(String owner, String parent) {
        if (inherits(owner, parent)) {
            return owner;
        }
        List<String> nested = family(owner).keySet().stream().map(type -> type.replace('/', '.'))
                .filter(type -> type.startsWith(owner + "$") && !isAbstract(type) && inherits(type, parent)).toList();
        return nested.size() == 1 ? nested.get(0) : null;
    }

    private static boolean matches(String method, String name) {
        int start = method.indexOf('(');
        if (start < 0 || !name.startsWith(method.substring(0, start))) {
            return false;
        }
        if (name.length() == start) {
            return true;
        }
        String parameters = Arrays.stream(Type.getArgumentTypes(method.substring(start))).map(Type::getClassName)
                .map(type -> type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1))
                .collect(Collectors.joining(", ", "(", ")"));
        return name.substring(start).equals(parameters);
    }

    /** The class and its supertypes, as far as they are classes of the project. */
    private SortedMap<String, ClassInfo> lineage(String type) {
        SortedMap<String, ClassInfo> known = lineages.get(type);
        if (known != null) {
            return known;
        }
        SortedMap<String, ClassInfo> lineage = new TreeMap<>();
        ArrayDeque<String> open = new ArrayDeque<>(List.of(internal(type)));
        while (!open.isEmpty()) {
            ClassInfo info = graph.classes().get(open.remove());
            if (info != null && lineage.putIfAbsent(info.name(), info) == null) {
                open.addAll(info.supertypes());
            }
        }
        lineages.put(type, lineage);
        return lineage;
    }

    private static String internal(String name) {
        return name.replace('.', '/');
    }
}
