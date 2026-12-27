package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.regex.Pattern;

/** Decides whether a framework can see a class through its annotations or supertypes without any reference to it. */
final class FrameworkTypes {

    private static final List<String> FRAMEWORKS = List.of("org/springframework/", "jakarta/", "javax/inject/",
            "grails/", "org/grails/", "org/aspectj/", "org/hibernate/");

    /**
     * Libraries whose annotations do not register anything and are not composed of a framework type, so that nothing
     * has to be read for them.
     */
    private static final List<String> HARMLESS = List.of("java/", "javax/", "groovy/", "org/codehaus/groovy/",
            "org/apache/groovy/", "kotlin/", "lombok/", "org/jetbrains/annotations/", "org/jspecify/",
            "com/fasterxml/jackson/", "tools/jackson/", "org/checkerframework/", "edu/umd/cs/findbugs/",
            "com/google/errorprone/", "org/apiguardian/", "org/junit/", "spock/", "org/spockframework/");

    /**
     * Types that cannot make a test class matter to another test: they register it nowhere, and leave nothing behind
     * that is meant for the rest of the JVM. Component scanning takes a class only for a stereotype, and none of these
     * is one.
     * <ul>
     * <li>The test support of Spring Framework ({@code org.springframework.test}), of Spring Boot (the {@code test}
     * packages of its modules), and of Spring Security: they configure the context of the annotated class or the
     * security context of its methods. {@code @TestConfiguration} and {@code @TestComponent} are stereotypes, which a
     * scan without the filter of Spring Boot takes, so they are not in the list.</li>
     * <li>{@code @ServiceConnection} and {@code @ImportTestcontainers}: they connect the context of the class with
     * a container. The container itself is a static field, whose initializer the rule for static state watches.</li>
     * <li>Injection points and {@code @Import}, which act on the class that carries them only if it is a bean or a
     * test, and {@code @Transactional}.</li>
     * <li>The test support of Grails: traits and base classes of specifications, the interfaces that the compiler makes of
     * the fields of these traits, and {@code @Integration}. That annotation also makes the class
     * {@code ApplicationContextAware}, which acts only on a bean and on the class itself.</li>
     * </ul>
     * Not in the list, among others: {@code jakarta.inject.Named}, which is a stereotype for component scanning, and
     * the test packages of other Spring projects, such as {@code @EmbeddedKafka}, which sets system properties.
     */
    private static final Pattern TEST_ONLY = Pattern.compile("org/springframework/test/.*"
            + "|org/springframework/boot/([a-z]+/)*test/(?!context/Test(Configuration|Component)$).*"
            + "|org/springframework/boot/testcontainers/(service/connection/ServiceConnection"
            + "|context/ImportTestcontainers)"
            + "|org/springframework/security/test/context/support/.*"
            + "|org/springframework/beans/factory/annotation/(Autowired|Value|Qualifier)"
            + "|org/springframework/context/annotation/Import"
            + "|org/springframework/transaction/annotation/Transactional"
            + "|jakarta/inject/Inject|jakarta/annotation/Resource|jakarta/transaction/Transactional"
            + "|jakarta/persistence/Persistence(Context|Unit)"
            + "|org/springframework/context/ApplicationContextAware"
            + "|(org/)?grails/testing/.*|grails/plugin/geb/.*|grails/gorm/transactions/(Rollback|Transactional)");

    private final List<Map<String, ClassInfo>> project;
    private final boolean hasBoot;
    private final LibraryAnnotations libraries;

    /** @param hasBoot the recording saw a shared context, so annotations of libraries matter on any class of the application */
    FrameworkTypes(List<Map<String, ClassInfo>> project, boolean hasBoot, LibraryAnnotations libraries) {
        this.project = project;
        this.hasBoot = hasBoot;
        this.libraries = libraries;
    }

    /**
     * @param type     the type of a framework, or the annotation of a library that could not be read
     * @param composed the annotation of a library that the framework type is behind, or {@code null}
     * @param unread   nothing says what {@code type} is composed of
     */
    private record Found(String type, String composed, boolean unread) {

        String describe() {
            String name = type.replace('/', '.');
            if (unread) {
                return name + ", which cannot be read from the class path of the tests that the gate was given";
            }
            return composed == null ? name : name + ", which " + composed.replace('/', '.') + " is composed of";
        }
    }

    /**
     * @param test the class holds tests, see {@link BootRules#isTestContainer}
     * @return what makes the class visible, as the end of a sentence, or {@code null}
     */
    String visibleThrough(ChangedClass changed, boolean test) {
        Found found = search(changed.annotations(), test, true, new HashSet<>());
        if (found == null) {
            found = search(changed.supertypes(), test, false, new HashSet<>());
        }
        return found == null ? null : found.describe();
    }

    private Found search(Collection<String> types, boolean test, boolean annotations, Set<String> seen) {
        for (String type : types) {
            if (!seen.add(type) || test && TEST_ONLY.matcher(type).matches()) {
                continue;
            }
            boolean inProject = false;
            for (Map<String, ClassInfo> classes : project) {
                ClassInfo info = classes.get(type);
                if (info != null) {
                    inProject = true;
                    Found found = search(annotations ? info.annotations() : info.supertypes(), test, annotations,
                            seen);
                    if (found != null) {
                        return found;
                    }
                }
            }
            if (inProject) {
                continue;
            }
            if (startsWith(type, FRAMEWORKS)) {
                return new Found(type, null, false);
            }
            if (annotations && !startsWith(type, HARMLESS)) {
                Found found = ofLibrary(type, test, seen);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * The annotation of a library. Its name says nothing: a stereotype of a framework can be behind it, and then
     * component scanning takes the class as it takes one with the stereotype itself. So the annotation counts if it is
     * composed of a framework type, and if it cannot be read. With a shared context it counts on any class of the
     * application, because a library can also act on its annotation by name, as an aspect does. A test class is no
     * bean of that context, so there the composition decides.
     */
    private Found ofLibrary(String type, boolean test, Set<String> seen) {
        if (hasBoot && !test) {
            return new Found(type, null, false);
        }
        Optional<Set<SortedSet<String>>> compositions = libraries.of(type);
        if (compositions.isEmpty()) {
            return new Found(type, null, true);
        }
        // Each test task has its own class path, and the class may run in any of them.
        for (SortedSet<String> composition : compositions.get()) {
            Found found = search(composition, test, true, seen);
            if (found != null) {
                return found.unread() ? found : new Found(found.type(), type, false);
            }
        }
        return null;
    }

    private static boolean startsWith(String type, List<String> prefixes) {
        return prefixes.stream().anyMatch(type::startsWith);
    }
}
