package com.triumphinteractive.testgate.runtime;

import java.util.Set;

/**
 * Finds a type by its name among the types that a class has. The JVM answers, from what it has loaded with the class:
 * no class loader is asked, and no library has to be there.
 */
final class Supertypes {

    private Supertypes() {
    }

    /** The class itself, or the first of its superclasses and interfaces, that has one of the names; or null. */
    static Class<?> find(Class<?> type, Set<String> names) {
        if (type == null) {
            return null;
        }
        if (names.contains(type.getName())) {
            return type;
        }
        Class<?> found = find(type.getSuperclass(), names);
        for (Class<?> implemented : type.getInterfaces()) {
            if (found != null) {
                break;
            }
            found = find(implemented, names);
        }
        return found;
    }
}
