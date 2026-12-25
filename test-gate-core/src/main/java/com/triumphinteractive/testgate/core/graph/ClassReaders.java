package com.triumphinteractive.testgate.core.graph;

import java.util.List;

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

    private ClassReaders() {
    }

    static boolean usedBy(ScannedClass type) {
        return isAmong(type.uses) || isAmong(type.annotations) || isAmong(type.interfaces)
                || (type.superName != null && isOne(type.superName));
    }

    private static boolean isAmong(Iterable<String> names) {
        for (String name : names) {
            if (isOne(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isOne(String name) {
        return TYPES.stream().anyMatch(name::startsWith);
    }
}
