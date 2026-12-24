package com.triumphinteractive.testgate.core.verify;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The classes that the project compiles, before or after the edit. Both languages prefer a class of the same package to an
 * import on demand, which the edited file alone does not show. Classes of libraries are not known here.
 */
public final class ProjectClasses {

    /** Spock's compiler puts it on every class that it transforms. */
    private static final String SPEC_METADATA = "org/spockframework/runtime/model/SpecMetadata";
    private static final String OBJECT = "java/lang/Object";

    private final Set<String> names;
    private final Set<String> specifications;
    private final Set<String> packages = new HashSet<>();
    private final Set<String> memberNames = new HashSet<>();
    /** Before and after the edit, by internal name; empty if only names are known. */
    private final List<Map<String, ClassInfo>> graphs;

    private ProjectClasses(Set<String> names, Set<String> specifications, List<Map<String, ClassInfo>> graphs) {
        this.graphs = graphs;
        this.names = names;
        this.specifications = specifications;
        for (String name : names) {
            packages.add(name.substring(0, Math.max(0, name.lastIndexOf('.'))));
            int separator = name.lastIndexOf('$');
            if (separator >= 0) {
                memberNames.add(name.substring(separator + 1));
            }
        }
    }

    /** @param head compiled from the edited sources */
    public static ProjectClasses of(DependencyGraph base, DependencyGraph head) {
        return new ProjectClasses(
                Stream.of(base, head).flatMap(graph -> graph.classes().keySet().stream())
                        .map(name -> name.replace('/', '.')).collect(Collectors.toSet()),
                head.classes().values().stream().filter(info -> info.annotations().contains(SPEC_METADATA))
                        .map(info -> info.name().replace('/', '.')).collect(Collectors.toSet()),
                List.of(base.classes(), head.classes()));
    }

    /** @param binaryNames for example {@code com.example.Outer$Inner} */
    public static ProjectClasses of(Collection<String> binaryNames) {
        return new ProjectClasses(Set.copyOf(binaryNames), null, List.of());
    }

    /** @param specifications those that Spock transformed when the edited sources were compiled */
    public static ProjectClasses of(Collection<String> binaryNames, Collection<String> specifications) {
        return new ProjectClasses(Set.copyOf(binaryNames), Set.copyOf(specifications), List.of());
    }

    /** Empty if there is no compiled class to ask. */
    Optional<Boolean> isSpecification(String binaryName) {
        return specifications == null || !contains(binaryName) ? Optional.empty()
                : Optional.of(specifications.contains(binaryName));
    }

    boolean contains(String binaryName) {
        return names.contains(binaryName);
    }

    boolean hasPackage(String name) {
        return packages.contains(name);
    }

    /** Whether a class with this simple name is declared in any other class, where a subclass can inherit it. */
    boolean hasMember(String simpleName) {
        return memberNames.contains(simpleName);
    }

    /**
     * Whether no supertype of the class can have a method with this name, before or after the edit. Every one of them
     * must be a class of the project or {@code Object}. A graph does not show abstract methods. An existing one has an
     * implementation that the graph does show, and a new one changes the shape of its class, which is not accepted.
     */
    boolean inheritsNoMethod(String binaryName, String method) {
        String owner = internal(binaryName);
        if (graphs.isEmpty() || !graphs.stream().allMatch(graph -> graph.containsKey(owner))) {
            return false;
        }
        for (String supertype : supertypes(owner)) {
            List<ClassInfo> infos = infos(supertype).toList();
            boolean safe = supertype.equals(OBJECT) || infos.size() == graphs.size()
                    && infos.stream().map(ClassInfo::shapeDigest).distinct().count() == 1
                    && infos.stream().flatMap(info -> info.methodDigests().keySet().stream())
                    .noneMatch(it -> it.startsWith(method + "("));
            if (!safe) {
                return false;
            }
        }
        return true;
    }

    /** Whether a supertype that is a class of the project declares this member class. */
    boolean inheritsMemberClass(String binaryName, String simpleName) {
        return supertypes(internal(binaryName)).stream()
                .anyMatch(supertype -> contains(supertype.replace('/', '.') + "$" + simpleName));
    }

    boolean hasSubclass(String binaryName) {
        return graphs.stream().flatMap(graph -> graph.values().stream())
                .anyMatch(info -> info.supertypes().contains(internal(binaryName)));
    }

    /**
     * Whether the class or a supertype has the annotation, directly or through annotations of the project. Annotations of
     * their members count too, because a graph does not separate them.
     *
     * @param wanted gets names with dots only
     */
    boolean hasAnnotation(String binaryName, Predicate<String> wanted) {
        Set<String> annotations = new HashSet<>();
        String owner = internal(binaryName);
        addAnnotations(annotations, owner);
        supertypes(owner).forEach(supertype -> addAnnotations(annotations, supertype));
        return annotations.stream().map(name -> name.replace('/', '.').replace('$', '.')).anyMatch(wanted);
    }

    private void addAnnotations(Set<String> annotations, String type) {
        infos(type).flatMap(info -> info.annotations().stream()).forEach(annotation -> {
            if (annotations.add(annotation)) {
                addAnnotations(annotations, annotation);
            }
        });
    }

    /** All that are visible: the supertypes of a library class are not. */
    private Set<String> supertypes(String type) {
        Set<String> found = new HashSet<>();
        addSupertypes(found, type);
        return found;
    }

    private void addSupertypes(Set<String> found, String type) {
        infos(type).flatMap(info -> info.supertypes().stream()).forEach(supertype -> {
            if (found.add(supertype)) {
                addSupertypes(found, supertype);
            }
        });
    }

    private Stream<ClassInfo> infos(String type) {
        return graphs.stream().filter(graph -> graph.containsKey(type)).map(graph -> graph.get(type));
    }

    private static String internal(String binaryName) {
        return binaryName.replace('.', '/');
    }
}
