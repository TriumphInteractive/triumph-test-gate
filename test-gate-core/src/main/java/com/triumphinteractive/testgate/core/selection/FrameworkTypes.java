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
     * Configure one test class and are not candidates for component scanning: the test packages of the Spring projects
     * (framework, Boot, Security, Kafka, Modulith, and so on), injection, and the test support of Grails.
     */
    private static final Pattern TEST_ONLY = Pattern.compile("org/springframework/([a-z]+/)*test/.*"
            + "|org/springframework/boot/testcontainers/.*"
            + "|org/springframework/beans/factory/annotation/(Autowired|Value|Qualifier)"
            + "|org/springframework/context/annotation/Import"
            + "|org/springframework/transaction/annotation/Transactional"
            + "|jakarta/inject/(Inject|Named)|jakarta/annotation/Resource|jakarta/transaction/Transactional"
            + "|jakarta/persistence/Persistence(Context|Unit)"
            + "|grails/testing/.*|grails/test/.*|grails/plugin/geb/.*|grails/gorm/transactions/(Rollback|Transactional)");

    private final List<Map<String, ClassInfo>> project;
    private final boolean hasBoot;

    /** @param hasBoot the recording saw a shared context, so annotations of unknown libraries matter */
    FrameworkTypes(List<Map<String, ClassInfo>> project, boolean hasBoot) {
        this.project = project;
        this.hasBoot = hasBoot;
    }

    /** @return the framework type that makes the class visible, or {@code null} */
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
