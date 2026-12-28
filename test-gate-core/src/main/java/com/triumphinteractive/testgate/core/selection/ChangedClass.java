package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * A class that differs between base and head. {@code base} is {@code null} if added, {@code head} if deleted.
 *
 * @param sharesName a private method that is new or gone has the name of another member of the class or of a relative, or
 *                   of a dynamic call on an object of unknown type.
 *                   Dynamic calls of Groovy can then get to another method than before without a difference in the caller
 */
record ChangedClass(String name, ClassInfo base, ClassInfo head, boolean sharesName) {

    static final String STATIC_INITIALIZER = "<clinit>()V";

    private static final Pattern ANONYMOUS = Pattern.compile(".+[$]\\d+");
    private static final Pattern CLOSURE = Pattern.compile(".+[$]_(.*_)?closure\\d+");

    static List<ChangedClass> between(DependencyGraph base, DependencyGraph head) {
        SortedSet<String> names = new TreeSet<>(base.classes().keySet());
        names.addAll(head.classes().keySet());
        List<ChangedClass> changed = new ArrayList<>();
        Relatives relatives = new Relatives(base, head);
        for (String name : names) {
            ClassInfo before = base.classes().get(name);
            ClassInfo after = head.classes().get(name);
            if (before == null || after == null || !before.shapeDigest().equals(after.shapeDigest())
                    || !before.methodDigests().equals(after.methodDigests())
                    || !before.supertypes().equals(after.supertypes())
                    || !before.annotations().equals(after.annotations())
                    || before.testClass() != after.testClass()
                    // Also those of a closure in an annotation. A graph of an older format has no digest.
                    || before.memberDigest() != null && after.memberDigest() != null
                            && !before.memberDigest().equals(after.memberDigest())) {
                changed.add(new ChangedClass(name, before, after,
                        before != null && after != null && relatives.shareAName(before, after)));
            }
        }
        return changed;
    }

    boolean addedOrDeleted() {
        return base == null || head == null;
    }

    boolean shapeChanged() {
        return addedOrDeleted() || sharesName || !base.shapeDigest().equals(head.shapeDigest())
                || !base.supertypes().equals(head.supertypes()) || !base.annotations().equals(head.annotations());
    }

    /** Neither the shape nor the static initializer differs, and the class exists on both sides. */
    boolean onlyBodiesChanged() {
        boolean initializer = base != null && base.methodDigests().containsKey(STATIC_INITIALIZER)
                || head != null && head.methodDigests().containsKey(STATIC_INITIALIZER);
        return !shapeChanged() && base.testClass() == head.testClass()
                && (!initializer || sameBody(STATIC_INITIALIZER));
    }

    /**
     * A class that the compiler made for an expression in a body: a Groovy closure, or an added or deleted anonymous
     * class. Only the code around it can create it, and that code is part of the unit. Closures have numbers through the
     * whole class, so a new one gives its name to another one, with other parameters and variables.
     *
     * <p>An anonymous class that exists on both sides is judged by its shape: it can have a new method that replaces an
     * inherited one, and a test that got the object from a static field has only the inherited one in its recording.
     * A closure always runs its own code.
     */
    boolean partOfABody() {
        return addedOrDeleted() && ANONYMOUS.matcher(name).matches()
                || CLOSURE.matcher(name).matches() && isClosure(base) && isClosure(head);
    }

    /** Whether reflection shows the same members as before. */
    boolean sameMembers() {
        return !shapeChanged() && base.memberDigest() != null
                && base.memberDigest().equals(head.memberDigest());
    }

    private static boolean isClosure(ClassInfo info) {
        return info == null || info.supertypes().contains("groovy/lang/Closure");
    }

    /** Whether a class with this static initializer, which only holds number literals, is gone. Nothing else saw them. */
    boolean lostOnlyLiterals() {
        return head == null && base != null
                && ClassInfo.GENERATED_BODY.equals(base.methodDigests().get(STATIC_INITIALIZER));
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
