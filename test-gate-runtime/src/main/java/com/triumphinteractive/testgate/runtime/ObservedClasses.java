package com.triumphinteractive.testgate.runtime;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Classes, known before they exist: a loader defines at most one class of a name. Loaders are compared by identity,
 * because they can define their own equality.
 */
final class ObservedClasses {

    private record Definition(WeakReference<ClassLoader> loader, String className) {

        private boolean is(ClassLoader otherLoader, String otherName) {
            return loader.get() == otherLoader && className.equals(otherName);
        }
    }

    private final List<Definition> definitions = new ArrayList<>();

    synchronized void add(ClassLoader loader, String className) {
        definitions.removeIf(known -> known.loader.get() == null || known.is(loader, className));
        definitions.add(new Definition(new WeakReference<>(loader), className));
    }

    synchronized boolean contains(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return loader != null && definitions.stream().anyMatch(known -> known.is(loader, type.getName()));
    }
}
