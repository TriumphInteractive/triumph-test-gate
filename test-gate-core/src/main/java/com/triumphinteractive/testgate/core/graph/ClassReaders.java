package com.triumphinteractive.testgate.core.graph;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Library types whose purpose is to read class files or to list the classes of a package. Whoever uses one may see every
 * class of the project, without a reference to any of them.
 */
final class ClassReaders {

    /** Internal names, or the beginning of them. */
    private static final List<String> TYPES = List.of(
            "com/tngtech/archunit/",
            "org/jmolecules/archunit/",
            "com/enofex/taikai/",
            // Not the annotations of the modules themselves: only what verifies, documents, or tests the structure.
            "org/springframework/modulith/core/",
            "org/springframework/modulith/docs/",
            "org/springframework/modulith/test/",
            "io/github/classgraph/",
            "org/reflections/",
            "com/google/common/reflect/ClassPath",
            "org/springframework/context/annotation/ClassPathScanningCandidateComponentProvider",
            "org/springframework/context/annotation/ClassPathBeanDefinitionScanner",
            "org/springframework/core/type/classreading/",
            // Not the writers: a class that only generates bytecode reads none.
            "org/objectweb/asm/ClassReader",
            "org/springframework/asm/ClassReader",
            "org/apache/bcel/",
            "javassist/",
            "jdepend/",
            "org/jboss/jandex/",
            "java/lang/classfile/",
            "com/openpojo/");

    /**
     * Count only in a test source set. Production code mostly looks for other resources with them, often while a context
     * boots, and every changed class would then be a change at boot.
     */
    private static final List<String> TYPES_IN_TESTS = List.of(
            "org/springframework/core/io/support/PathMatchingResourcePatternResolver");

    /**
     * Methods that list the classes of a package, in types that mostly do other things.
     *
     * @param owner  beginning of the internal name
     * @param method beginning of the name
     */
    private record Call(String owner, String method) {
    }

    private static final List<Call> CALLS = List.of(
            new Call("nl/jqno/equalsverifier/", "forPackage"),
            new Call("org/junit/platform/commons/support/ReflectionSupport", "findAllClassesIn"),
            new Call("org/junit/platform/commons/support/ReflectionSupport", "streamAllClassesIn"),
            new Call("org/junit/platform/commons/util/ReflectionUtils", "findAllClassesIn"),
            new Call("org/junit/platform/commons/util/ReflectionUtils", "streamAllClassesIn"));

    /** A string that can be the name of a class, in the binary or in the internal form. */
    private static final Pattern CLASS_NAME = Pattern.compile("[\\w$]+(?:[./][\\w$]+)+");

    private ClassReaders() {
    }

    /** The types that the class names: with a typed reference, or with a string by which it can load one. */
    static Set<String> namedBy(ScannedClass type) {
        Set<String> named = new HashSet<>(type.uses);
        named.addAll(type.annotations);
        named.addAll(type.interfaces);
        if (type.superName != null) {
            named.add(type.superName);
        }
        for (String string : type.strings) {
            if (CLASS_NAME.matcher(string).matches()) {
                named.add(string.replace('.', '/'));
            }
        }
        return named;
    }

    /**
     * @param named           what {@link #namedBy} returned for the class
     * @param inTestSourceSet whether the class comes from a class directory of a test task
     */
    static boolean usedBy(ScannedClass type, Set<String> named, boolean inTestSourceSet) {
        return isAmong(named, TYPES) || inTestSourceSet && isAmong(named, TYPES_IN_TESTS) || type.listsClasses
                // A call by name has no owner: reflection, and the dynamic calls and method pointers of Groovy. The
                // class must also name the type.
                || CALLS.stream().anyMatch(call -> isAmong(named, List.of(call.owner))
                        && type.listingNames.stream().anyMatch(method -> method.startsWith(call.method)));
    }

    /** A call or a method reference with a static type. */
    static boolean isListing(String owner, String method) {
        return CALLS.stream().anyMatch(call -> owner.startsWith(call.owner) && method.startsWith(call.method));
    }

    /** A call of this name may be one of {@link #CALLS}. It depends on the receiver, which a call by name lacks. */
    static boolean mayBeListing(String method) {
        return CALLS.stream().anyMatch(call -> method.startsWith(call.method));
    }

    private static boolean isAmong(Iterable<String> names, List<String> types) {
        for (String name : names) {
            if (types.stream().anyMatch(name::startsWith)) {
                return true;
            }
        }
        return false;
    }
}
