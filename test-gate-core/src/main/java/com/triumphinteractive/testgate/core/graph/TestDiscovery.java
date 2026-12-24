package com.triumphinteractive.testgate.core.graph;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.objectweb.asm.Opcodes;

/**
 * Finds the classes that JUnit Platform would run, from class files alone.
 *
 * <p>Libraries are not scanned, so some questions have no certain answer. Then a class counts as a test, because a
 * needless entry is visible (the run check misses its report) and an omitted one is not:
 * <ul>
 *   <li>A superclass from an unknown library could declare tests.
 *   <li>An unknown library annotation on a method that JUnit could run could be a composed test annotation.
 *   <li>An unknown library interface could declare tests as default methods. Test helpers implement library interfaces
 *       all the time, so this counts only if the class or a supertype has some JUnit annotation.
 * </ul>
 * Libraries below {@link #WITHOUT_TESTS} are known to declare neither. An unknown annotation on a class or a field is
 * not taken as a sign of a test.
 */
final class TestDiscovery {

    private static final String SPECIFICATION = "spock/lang/Specification";
    /** Spock's compiler puts it on every specification, also if the base class comes from a library. */
    private static final String SPEC_METADATA = "org/spockframework/runtime/model/SpecMetadata";
    private static final String NESTED = "org/junit/jupiter/api/Nested";
    private static final Set<String> TEST_SUPERTYPES = Set.of(SPECIFICATION, "junit/framework/TestCase");
    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "org/junit/platform/commons/annotation/Testable",
            "org/junit/platform/suite/api/Suite",
            "org/junit/jupiter/api/Test",
            "org/junit/jupiter/api/RepeatedTest",
            "org/junit/jupiter/api/TestFactory",
            "org/junit/jupiter/api/TestTemplate",
            "org/junit/jupiter/params/ParameterizedTest",
            "org/junit/Test",
            "org/testng/annotations/Test",
            "net/jqwik/api/Property",
            "net/jqwik/api/Example",
            "com/tngtech/archunit/junit/ArchTest");
    private static final List<String> WITHOUT_TESTS = List.of(
            "java/", "javax/", "jakarta/", "groovy/", "kotlin/", "org/codehaus/groovy/", "org/apache/groovy/",
            "org/junit/", "org/spockframework/", "spock/", "org/springframework/", "grails/", "org/grails/",
            "org/mockito/", "org/hibernate/", "org/aspectj/", "org/jetbrains/", "org/jspecify/", "org/slf4j/",
            "org/assertj/", "org/hamcrest/", "org/testcontainers/", "org/openqa/selenium/", "geb/",
            "com/fasterxml/jackson/", "tools/jackson/", "io/micrometer/", "net/bytebuddy/", "lombok/");

    private final Map<String, ScannedClass> classes;

    TestDiscovery(Map<String, ScannedClass> classes) {
        this.classes = classes;
    }

    /** @return top-level class to the classes in it that run on their own, by internal name */
    SortedMap<String, SortedSet<String>> find(Collection<ScannedClass> candidates) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        for (ScannedClass candidate : candidates) {
            if (runsOnItsOwn(candidate) && containsTests(candidate, new HashSet<>())) {
                result.computeIfAbsent(topLevel(candidate), key -> new TreeSet<>()).add(candidate.name);
            }
        }
        return result;
    }

    private static boolean runsOnItsOwn(ScannedClass candidate) {
        return (candidate.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE | Opcodes.ACC_SYNTHETIC
                        | Opcodes.ACC_MODULE)) == 0
                && !candidate.localOrAnonymous
                && (candidate.outerName == null || candidate.staticMember);
    }

    private String topLevel(ScannedClass start) {
        ScannedClass current = start;
        while (current.outerName != null && classes.containsKey(current.outerName)) {
            current = classes.get(current.outerName);
        }
        return current.outerName == null ? current.name : current.outerName;
    }

    private boolean containsTests(ScannedClass candidate, Set<String> visitedContainers) {
        if (!visitedContainers.add(candidate.name)) {
            return false;
        }
        // Subclasses first, so that an override without an annotation hides the test method that it overrides.
        Set<String> supertypes = new LinkedHashSet<>();
        collectSupertypes(candidate.name, supertypes);
        boolean jupiter = supertypes.stream().map(classes::get).anyMatch(type -> type != null
                && type.annotations.stream().anyMatch(name -> name.startsWith("org/junit/")));
        Set<String> overridden = new HashSet<>();
        for (String name : supertypes) {
            ScannedClass type = classes.get(name);
            if (type == null) {
                if (TEST_SUPERTYPES.contains(name)) {
                    return true;
                }
                boolean superclass = supertypes.stream().map(classes::get)
                        .anyMatch(user -> user != null && name.equals(user.superName));
                if (!knownWithoutTests(name) && (superclass || jupiter)) {
                    return true;
                }
            } else if (type.classAnnotations.contains(SPEC_METADATA)
                    || type.classAnnotations.stream().anyMatch(this::testAnnotation)
                    || type.fieldAnnotations.stream().anyMatch(this::testAnnotation)
                    || hasTestMethod(type, overridden)) {
                return true;
            } else {
                for (String member : type.memberClasses) {
                    ScannedClass nested = classes.get(member);
                    if (nested != null && !nested.staticMember && (nested.access & Opcodes.ACC_ABSTRACT) == 0
                            && nested.classAnnotations.stream().anyMatch(this::nestedAnnotation)
                            && containsTests(nested, visitedContainers)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void collectSupertypes(String name, Set<String> result) {
        for (String current = name; current != null; ) {
            result.add(current);
            ScannedClass type = classes.get(current);
            current = type == null ? null : type.superName;
        }
        for (String type : List.copyOf(result)) {
            if (classes.containsKey(type)) {
                classes.get(type).interfaces.stream()
                        .filter(parent -> !result.contains(parent))
                        .forEach(parent -> collectSupertypes(parent, result));
            }
        }
    }

    private boolean hasTestMethod(ScannedClass type, Set<String> overridden) {
        for (ScannedClass.Method method : type.methods) {
            if ((method.access() & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != 0) {
                continue;
            }
            boolean visible = (method.access() & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
            String packageName = type.name.substring(0, type.name.lastIndexOf('/') + 1);
            String signature = method.name() + method.descriptor();
            boolean hidden = overridden.contains(signature) && (visible || overridden.contains(packageName + signature));
            overridden.add(signature);
            overridden.add(packageName + signature);
            if (!hidden && (method.access() & Opcodes.ACC_ABSTRACT) == 0
                    && method.annotations().stream()
                            .anyMatch(name -> testAnnotation(name) || unknownAnnotation(name))) {
                return true;
            }
        }
        return false;
    }

    private boolean testAnnotation(String name) {
        return carries(name, TEST_ANNOTATIONS, new HashSet<>());
    }

    private boolean nestedAnnotation(String name) {
        return carries(name, Set.of(NESTED), new HashSet<>());
    }

    private boolean carries(String name, Set<String> wanted, Set<String> visited) {
        if (wanted.contains(name)) {
            return true;
        }
        ScannedClass annotation = classes.get(name);
        return annotation != null && visited.add(name)
                && annotation.classAnnotations.stream().anyMatch(meta -> carries(meta, wanted, visited));
    }

    private boolean unknownAnnotation(String name) {
        return !classes.containsKey(name) && !knownWithoutTests(name);
    }

    private static boolean knownWithoutTests(String name) {
        return WITHOUT_TESTS.stream().anyMatch(name::startsWith);
    }
}
