package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Decides whether a framework can see a class through its annotations or supertypes without any reference to it. */
final class FrameworkTypes {

    private static final List<String> FRAMEWORKS = List.of("org/springframework/", "jakarta/", "javax/inject/",
            "grails/", "org/grails/", "org/aspectj/", "org/hibernate/");

    /** Libraries whose annotations do not register anything. An unknown library may use a Spring meta-annotation. */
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
     * <li>The test support of Grails: traits and base classes of specifications, and {@code @Integration}.</li>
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
            + "|grails/testing/.*|grails/plugin/geb/.*|grails/gorm/transactions/(Rollback|Transactional)");

    private final List<Map<String, ClassInfo>> project;
    private final boolean hasBoot;

    /** @param hasBoot the recording saw a shared context, so annotations of unknown libraries matter */
    FrameworkTypes(List<Map<String, ClassInfo>> project, boolean hasBoot) {
        this.project = project;
        this.hasBoot = hasBoot;
    }

    /**
     * @param test the class holds tests, see {@link BootRules#isTestContainer}
     * @return the framework type that makes the class visible, or {@code null}
     */
    String visibleThrough(ChangedClass changed, boolean test) {
        String annotation = search(changed.annotations(), test, true, new HashSet<>());
        return annotation != null ? annotation : search(changed.supertypes(), test, false, new HashSet<>());
    }

    private String search(Collection<String> types, boolean test, boolean annotations, Set<String> seen) {
        for (String type : types) {
            if (!seen.add(type) || test && TEST_ONLY.matcher(type).matches()) {
                continue;
            }
            boolean inProject = false;
            for (Map<String, ClassInfo> classes : project) {
                ClassInfo info = classes.get(type);
                if (info != null) {
                    inProject = true;
                    String found = search(annotations ? info.annotations() : info.supertypes(), test, annotations,
                            seen);
                    if (found != null) {
                        return found;
                    }
                }
            }
            if (!inProject && (startsWith(type, FRAMEWORKS)
                    || annotations && hasBoot && !test && !startsWith(type, HARMLESS))) {
                return type;
            }
        }
        return null;
    }

    private static boolean startsWith(String type, List<String> prefixes) {
        return prefixes.stream().anyMatch(type::startsWith);
    }
}
