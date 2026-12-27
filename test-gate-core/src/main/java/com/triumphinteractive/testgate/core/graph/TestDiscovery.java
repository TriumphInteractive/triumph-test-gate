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
 * <p>The scanner cannot read libraries, so some questions have no certain answer. Then a concrete class of a test source
 * set counts as a test, but as an undecided one: only a run can tell. These are the open questions:
 * <ul>
 *   <li>A superclass or interface from a library could declare tests. Only the JDK and the language runtimes in
 *       {@link #RUNTIMES}, which compilers add to every class, are known to declare none.
 *   <li>An unknown library annotation on a class, a field, or a method that JUnit could run could be a composed test
 *       annotation, also if it is only found on an annotation of the project. Libraries below
 *       {@link #WITHOUT_TEST_ANNOTATIONS} are known to have none.
 *   <li>The JUnit vintage engine also takes a class with a runner, with {@code @Ignore}, or with a public method
 *       {@code suite()}, whatever that returns.
 * </ul>
 */
public final class TestDiscovery {

    /** Spock's compiler puts it on every specification, also if the base class comes from a library. */
    private static final String SPEC_METADATA = "org/spockframework/runtime/model/SpecMetadata";
    /** Spock's compiler puts it on every feature method, which is a test. */
    private static final String FEATURE_METADATA = "org/spockframework/runtime/model/FeatureMetadata";
    private static final String NESTED = "org/junit/jupiter/api/Nested";
    private static final Set<String> VINTAGE_ANNOTATIONS = Set.of("org/junit/runner/RunWith", "org/junit/Ignore");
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
    private static final List<String> RUNTIMES = List.of(
            "groovy/lang/", "org/codehaus/groovy/", "kotlin/");
    private static final List<String> WITHOUT_TEST_ANNOTATIONS = List.of(
            "java/", "javax/", "jakarta/", "groovy/", "kotlin/", "org/codehaus/groovy/", "org/apache/groovy/",
            "org/junit/", "org/spockframework/", "spock/", "org/springframework/", "grails/", "org/grails/",
            "org/mockito/", "org/hibernate/", "org/aspectj/", "org/jetbrains/", "org/jspecify/", "org/slf4j/",
            "org/assertj/", "org/hamcrest/", "org/testcontainers/", "org/openqa/selenium/", "geb/",
            "com/fasterxml/jackson/", "tools/jackson/", "io/micrometer/", "net/bytebuddy/", "lombok/",
            "org/apiguardian/", "org/checkerframework/", "com/google/errorprone/annotations/",
            "edu/umd/cs/findbugs/annotations/");

    private final Map<String, ScannedClass> classes;

    TestDiscovery(Map<String, ScannedClass> classes) {
        this.classes = classes;
    }

    private enum Answer {
        NO, UNDECIDED, YES;

        Answer or(Answer other) {
            return compareTo(other) >= 0 ? this : other;
        }

        Answer and(Answer other) {
            return compareTo(other) <= 0 ? this : other;
        }
    }

    /**
     * All by internal name.
     *
     * @param containers top-level class to every container visited during discovery, including inherited ones
     * @param undecided  top-level classes in which no container certainly has a test
     */
    record Found(SortedMap<String, SortedSet<String>> containers, SortedSet<String> undecided) {
    }

    Found find(Collection<ScannedClass> candidates) {
        SortedMap<String, SortedSet<String>> result = new TreeMap<>();
        Set<String> certain = new HashSet<>();
        for (ScannedClass candidate : candidates) {
            Set<String> visited = new HashSet<>();
            Answer answer = runsOnItsOwn(candidate) ? containsTests(candidate, visited) : Answer.NO;
            if (answer != Answer.NO) {
                String topLevel = topLevel(candidate);
                result.computeIfAbsent(topLevel, key -> new TreeSet<>()).addAll(visited);
                if (answer == Answer.YES) {
                    certain.add(topLevel);
                }
            }
        }
        SortedSet<String> undecided = new TreeSet<>(result.keySet());
        undecided.removeAll(certain);
        return new Found(result, undecided);
    }

    /** Whether an annotation of a class or its members makes a test certainly, without those of the project. */
    public static boolean marksTests(ClassInfo type) {
        return type.annotations().stream()
                .anyMatch(name -> TEST_ANNOTATIONS.contains(name) || name.equals(FEATURE_METADATA));
    }

    /** Whether a type that the project does not have could declare tests that its subclasses inherit. */
    public static boolean canDeclareTests(String libraryType) {
        return !harmlessSupertype(libraryType);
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

    private Answer containsTests(ScannedClass candidate, Set<String> visitedContainers) {
        Answer answer = Answer.NO;
        if (!visitedContainers.add(candidate.name)) {
            return answer;
        }
        // Subclasses first, so that an override without an annotation hides the test method that it overrides.
        Set<String> supertypes = new LinkedHashSet<>();
        collectSupertypes(candidate.name, supertypes);
        Set<String> overridden = new HashSet<>();
        for (String name : supertypes) {
            ScannedClass type = classes.get(name);
            if (type == null) {
                answer = answer.or(harmlessSupertype(name) ? Answer.NO : Answer.UNDECIDED);
                continue;
            }
            // Even after a definite test, finish the family. Another container may change independently.
            if (type.classAnnotations.contains(SPEC_METADATA)) {
                answer = Answer.YES;
            }
            answer = answer.or(carries(type.classAnnotations, TEST_ANNOTATIONS))
                    .or(carries(type.fieldAnnotations, TEST_ANNOTATIONS))
                    .or(hasTestMethod(type, overridden));
            for (String member : type.memberClasses) {
                ScannedClass nested = classes.get(member);
                if (nested != null && !nested.staticMember && (nested.access & Opcodes.ACC_ABSTRACT) == 0) {
                    Answer runs = carries(nested.classAnnotations, Set.of(NESTED));
                    if (runs != Answer.NO) {
                        answer = answer.or(runs.and(containsTests(nested, visitedContainers)));
                    }
                }
            }
        }
        return answer;
    }

    private void collectSupertypes(String name, Set<String> result) {
        for (String current = name; current != null; ) {
            if (!result.add(current)) {
                break;
            }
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

    private Answer hasTestMethod(ScannedClass type, Set<String> overridden) {
        Answer answer = Answer.NO;
        for (ScannedClass.Method method : type.methods) {
            if ((method.access() & Opcodes.ACC_PUBLIC) != 0 && method.name().equals("suite")
                    && method.descriptor().startsWith("()")) {
                answer = answer.or(Answer.UNDECIDED);
            }
            if ((method.access() & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) != 0) {
                continue;
            }
            boolean visible = (method.access() & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
            String packageName = type.name.substring(0, type.name.lastIndexOf('/') + 1);
            String signature = method.name() + method.descriptor();
            boolean hidden = overridden.contains(signature) && (visible || overridden.contains(packageName + signature));
            overridden.add(signature);
            overridden.add(packageName + signature);
            if (hidden || (method.access() & Opcodes.ACC_ABSTRACT) != 0) {
                continue;
            }
            answer = answer.or(carries(method.annotations(), TEST_ANNOTATIONS));
        }
        return answer;
    }

    /** Whether one of the annotations is a wanted one, or carries one at any depth. */
    private Answer carries(Collection<String> annotations, Set<String> wanted) {
        return carries(annotations, wanted, new HashSet<>());
    }

    private Answer carries(Collection<String> annotations, Set<String> wanted, Set<String> visited) {
        Answer answer = Answer.NO;
        for (String name : annotations) {
            if (wanted.contains(name)) {
                return Answer.YES;
            }
            if (!visited.add(name)) {
                continue;
            }
            ScannedClass annotation = classes.get(name);
            if (annotation != null) {
                answer = answer.or(carries(annotation.classAnnotations, wanted, visited));
            } else if (VINTAGE_ANNOTATIONS.contains(name)
                    || WITHOUT_TEST_ANNOTATIONS.stream().noneMatch(name::startsWith)) {
                answer = answer.or(Answer.UNDECIDED);
            }
        }
        return answer;
    }

    private static boolean harmlessSupertype(String name) {
        return RUNTIMES.stream().anyMatch(name::startsWith)
                || ClassLoader.getPlatformClassLoader().getResource(name + ".class") != null;
    }
}
