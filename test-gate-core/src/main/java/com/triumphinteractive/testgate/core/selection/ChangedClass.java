package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;

/** A class that differs between base and head. {@code base} is {@code null} if added, {@code head} if deleted. */
record ChangedClass(String name, ClassInfo base, ClassInfo head) {

    static final String STATIC_INITIALIZER = "<clinit>()V";

    static List<ChangedClass> between(DependencyGraph base, DependencyGraph head) {
        SortedSet<String> names = new TreeSet<>(base.classes().keySet());
        names.addAll(head.classes().keySet());
        List<ChangedClass> changed = new ArrayList<>();
        for (String name : names) {
            ClassInfo before = base.classes().get(name);
            ClassInfo after = head.classes().get(name);
            if (before == null || after == null || !before.shapeDigest().equals(after.shapeDigest())
                    || !before.methodDigests().equals(after.methodDigests())
                    || !before.supertypes().equals(after.supertypes())
                    || !before.annotations().equals(after.annotations())
                    || before.testClass() != after.testClass()) {
                changed.add(new ChangedClass(name, before, after));
            }
        }
        return changed;
    }

    boolean addedOrDeleted() {
        return base == null || head == null;
    }

    boolean shapeChanged() {
        return addedOrDeleted() || !base.shapeDigest().equals(head.shapeDigest())
                || !base.supertypes().equals(head.supertypes()) || !base.annotations().equals(head.annotations());
    }

    /** Neither the shape nor the static initializer differs, and the class exists on both sides. */
    boolean onlyBodiesChanged() {
        boolean initializer = base != null && base.methodDigests().containsKey(STATIC_INITIALIZER)
                || head != null && head.methodDigests().containsKey(STATIC_INITIALIZER);
        return !shapeChanged() && base.testClass() == head.testClass()
                && (!initializer || sameBody(STATIC_INITIALIZER));
    }

    /** False also for a body that neither side knows. A missing body equals a generated one. */
    boolean sameBody(String method) {
        if (addedOrDeleted()) {
            return false;
        }
        String before = base.methodDigests().get(method);
        String after = head.methodDigests().get(method);
        return (before != null || after != null)
                && Objects.requireNonNullElse(before, ClassInfo.GENERATED_BODY)
                        .equals(Objects.requireNonNullElse(after, ClassInfo.GENERATED_BODY));
    }

    /** Whether the class got a method that is not a generated one. */
    boolean gained(String method) {
        return !addedOrDeleted() && !hasOwn(base, method) && hasOwn(head, method);
    }

    private static boolean hasOwn(ClassInfo info, String method) {
        String digest = info.methodDigests().get(method);
        return digest != null && !digest.equals(ClassInfo.GENERATED_BODY);
    }

    boolean interfaceType() {
        return base != null && base.interfaceType() || head != null && head.interfaceType();
    }

    boolean testClass() {
        return (head != null ? head : base).testClass();
    }

    SortedSet<String> annotations() {
        SortedSet<String> result = new TreeSet<>();
        if (base != null) {
            result.addAll(base.annotations());
        }
        if (head != null) {
            result.addAll(head.annotations());
        }
        return result;
    }

    SortedSet<String> supertypes() {
        SortedSet<String> result = new TreeSet<>();
        if (base != null) {
            result.addAll(base.supertypes());
        }
        if (head != null) {
            result.addAll(head.supertypes());
        }
        return result;
    }

    List<String> sources() {
        SortedSet<String> result = new TreeSet<>();
        if (base != null && base.sourceFile() != null) {
            result.add(base.sourceFile());
        }
        if (head != null && head.sourceFile() != null) {
            result.add(head.sourceFile());
        }
        return List.copyOf(result);
    }
}
