package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/** A class that differs between base and head. {@code base} is {@code null} if added, {@code head} if deleted. */
record ChangedClass(String name, ClassInfo base, ClassInfo head) {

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

    /** False also for a body that is unknown on either side. */
    boolean sameBody(String method) {
        if (addedOrDeleted()) {
            return false;
        }
        String before = base.methodDigests().get(method);
        return before != null && before.equals(head.methodDigests().get(method));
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
