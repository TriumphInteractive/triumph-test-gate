package com.triumphinteractive.testgate.core.verify;

import com.triumphinteractive.testgate.core.verify.SourceModel.MemberModel;
import com.triumphinteractive.testgate.core.verify.SourceModel.TypeModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** The language-neutral part: existing declarations keep their order and shape, additions pass a language rule. */
abstract class AbstractSourceVerifier<S, N> implements TestSourceVerifier {

    /** Parsing time can explode long before the stack overflows. */
    private static final int MAX_NESTING = 250;

    @Override
    public final Verdict verify(String fileName, String baseSource, String headSource) {
        try {
            compare(parse(fileName, baseSource, "base"), parse(fileName, headSource, "head"));
            return Verdict.passed();
        } catch (Rejection rejection) {
            return Verdict.rejected(rejection.getMessage());
        } catch (StackOverflowError error) {
            return Verdict.rejected("source is nested too deeply to verify");
        } catch (RuntimeException | AssertionError | LinkageError error) {
            // LinkageError: a stack overflow inside a static initializer breaks that class for the rest of the process.
            return Verdict.rejected("source cannot be verified: " + error.getClass().getSimpleName() + firstLine(error));
        }
    }

    abstract S parseSource(String fileName, String source);

    abstract SourceModel<N> model(S source);

    abstract void compareImports(S base, S head, Set<String> baseNames);

    /** Throws a {@link Rejection} unless {@code added} cannot influence existing tests. */
    abstract void checkAddition(Addition<S, N> addition);

    /** Whether a member with a different shape only gained data rows. */
    abstract boolean isExtension(S head, TypeModel<N> headType, MemberModel<N> base, MemberModel<N> changed);

    /**
     * @param enclosing head types around the addition, outermost first; the last one declares it
     * @param last      no existing member follows
     */
    record Addition<S, N>(S head, SourceModel<N> base, List<TypeModel<N>> enclosing, MemberModel<N> added,
                          boolean last) {

        TypeModel<N> owner() {
            return enclosing.getLast();
        }
    }

    /**
     * Rejects what the edited file alone does not show.
     * A new method or member class of a class also wins over a default
     * method, an import, or an outer declaration that code in a subclass means.
     *
     * @param project   {@code null} if the classes of the project are not known
     * @param enclosing binary names of the types around the addition, outermost first
     */
    static void requireNoSubclass(String label, ProjectClasses project, List<String> enclosing) {
        if (project != null && project.hasSubclass(enclosing.getLast())) {
            throw new Rejection(label + " can change the meaning of a name in a subclass of '"
                    + KnownAnnotations.simpleName(enclosing.getLast().replace('$', '.')) + "'");
        }
    }

    /** Like the annotations in the file, but those that a type inherits or that an annotation of the project carries. */
    static boolean hasProjectAnnotation(ProjectClasses project, List<String> enclosing, Predicate<String> wanted) {
        return project != null && enclosing.stream().anyMatch(type -> project.hasAnnotation(type, wanted));
    }

    static void requireNoInheritedClass(String label, ProjectClasses project, List<String> enclosing, String name) {
        if (project != null && project.inheritsMemberClass(enclosing.getLast(), name)) {
            throw new Rejection(label + " hides a class of a supertype of '"
                    + KnownAnnotations.simpleName(enclosing.getLast().replace('$', '.')) + "'");
        }
    }

    private S parse(String fileName, String source, String side) {
        if (source == null) {
            throw new Rejection(side + " source is missing");
        }
        try {
            checkNesting(source);
            String text = source.startsWith("\uFEFF") ? source.substring(1) : source;
            return parseSource(fileName, text.replace("\r\n", "\n"));
        } catch (Rejection rejection) {
            throw new Rejection(side + " source does not parse: " + rejection.getMessage());
        }
    }

    /** Counts brackets in strings and comments too: only the order of magnitude matters. */
    private static void checkNesting(String source) {
        int depth = 0;
        for (int i = 0; i < source.length(); i++) {
            switch (source.charAt(i)) {
                case '(', '[', '{' -> depth++;
                case ')', ']', '}' -> depth = Math.max(0, depth - 1);
                default -> {
                }
            }
            if (depth > MAX_NESTING) {
                throw new Rejection("nested too deeply");
            }
        }
    }

    private void compare(S baseSource, S headSource) {
        SourceModel<N> base = model(baseSource);
        SourceModel<N> head = model(headSource);
        if (!base.rest().equals(head.rest())) {
            throw new Rejection("the package or another file-level declaration changed");
        }
        compareImports(baseSource, headSource, base.names());
        List<MemberModel<N>> baseTypes = topLevel(base);
        List<MemberModel<N>> headTypes = topLevel(head);
        List<MemberModel<N>> added = new ArrayList<>();
        for (Pair<N> pair : align(baseTypes, headTypes, added)) {
            compareType(baseSource, headSource, base, List.of(), pair.base().type(), pair.head().type());
        }
        if (!added.isEmpty()) {
            throw new Rejection(added.getFirst().label() + " was added outside of the existing types");
        }
    }

    private List<MemberModel<N>> topLevel(SourceModel<N> model) {
        return model.types().stream()
                .map(type -> new MemberModel<>("type '" + type.name() + "'", type.name(), type.header(), type, type.node()))
                .toList();
    }

    private void compareType(S baseSource, S headSource, SourceModel<N> base, List<TypeModel<N>> outer,
                             TypeModel<N> baseType, TypeModel<N> headType) {
        if (!baseType.header().equals(headType.header())) {
            throw new Rejection("type '" + baseType.name() + "' changed its annotations, modifiers, or supertypes");
        }
        List<TypeModel<N>> enclosing = new ArrayList<>(outer);
        enclosing.add(headType);
        List<MemberModel<N>> added = new ArrayList<>();
        List<Pair<N>> pairs = align(baseType.members(), headType.members(), added);
        for (Pair<N> pair : pairs) {
            if (pair.base().type() != null && pair.head().type() != null) {
                compareType(baseSource, headSource, base, enclosing, pair.base().type(), pair.head().type());
            } else if (!pair.base().shape().equals(pair.head().shape())
                    && !isExtension(headSource, headType, pair.base(), pair.head())) {
                throw new Rejection(pair.base().label() + " changed");
            }
        }
        int lastExisting = pairs.isEmpty() ? -1 : indexOf(headType.members(), pairs.getLast().head());
        for (MemberModel<N> member : added) {
            boolean last = indexOf(headType.members(), member) > lastExisting;
            checkAddition(new Addition<>(headSource, base, List.copyOf(enclosing), member, last));
        }
    }

    private static <N> int indexOf(List<MemberModel<N>> members, MemberModel<N> wanted) {
        for (int i = 0; i < members.size(); i++) {
            if (members.get(i) == wanted) {
                return i;
            }
        }
        throw new IllegalStateException("not a member: " + wanted.label());
    }

    private record Pair<N>(MemberModel<N> base, MemberModel<N> head) {
    }

    /** Pairs every base member with its head counterpart in the same relative order. */
    private static <N> List<Pair<N>> align(List<MemberModel<N>> base, List<MemberModel<N>> head,
                                           List<MemberModel<N>> added) {
        var headCounts = head.stream().collect(Collectors.groupingBy(MemberModel::key, Collectors.counting()));
        var baseCounts = base.stream().collect(Collectors.groupingBy(MemberModel::key, Collectors.counting()));
        for (MemberModel<N> member : base) {
            if (headCounts.getOrDefault(member.key(), 0L) < baseCounts.get(member.key())) {
                throw new Rejection(member.label() + " was removed or has another signature");
            }
        }
        List<Pair<N>> pairs = new ArrayList<>();
        for (MemberModel<N> member : head) {
            int next = pairs.size();
            if (next < base.size() && base.get(next).key().equals(member.key())) {
                pairs.add(new Pair<>(base.get(next), member));
            } else {
                added.add(member);
            }
        }
        if (pairs.size() < base.size()) {
            throw new Rejection(base.get(pairs.size()).label() + " is no longer in its original order");
        }
        return pairs;
    }

    static String firstLine(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? "" : ": " + message.strip().lines().findFirst().orElse("");
    }
}
