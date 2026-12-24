package com.triumphinteractive.testgate.core.verify;

import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * The classes that the project compiles, before or after the edit. Both languages prefer a class of the same package to an
 * import on demand, which the edited file alone does not show. Classes of libraries are not known here.
 */
public final class ProjectClasses {

    private final Set<String> names;
    private final Set<String> specifications;
    private final Set<String> packages = new HashSet<>();
    private final Set<String> memberNames = new HashSet<>();

    private ProjectClasses(Set<String> names, Set<String> specifications) {
        this.names = names;
        this.specifications = specifications;
        for (String name : names) {
            packages.add(name.substring(0, Math.max(0, name.lastIndexOf('.'))));
            int separator = name.lastIndexOf('$');
            if (separator >= 0) {
                memberNames.add(name.substring(separator + 1));
            }
        }
    }

    /** @param binaryNames for example {@code com.example.Outer$Inner} */
    public static ProjectClasses of(Collection<String> binaryNames) {
        return new ProjectClasses(Set.copyOf(binaryNames), null);
    }

    /** @param specifications those that Spock transformed when the edited sources were compiled */
    public static ProjectClasses of(Collection<String> binaryNames, Collection<String> specifications) {
        return new ProjectClasses(Set.copyOf(binaryNames), Set.copyOf(specifications));
    }

    /** Empty if there is no compiled class to ask. */
    Optional<Boolean> isSpecification(String binaryName) {
        return specifications == null || !contains(binaryName) ? Optional.empty()
                : Optional.of(specifications.contains(binaryName));
    }

    boolean contains(String binaryName) {
        return names.contains(binaryName);
    }

    boolean hasPackage(String name) {
        return packages.contains(name);
    }

    /** Whether a class with this simple name is declared in any other class, where a subclass can inherit it. */
    boolean hasMember(String simpleName) {
        return memberNames.contains(simpleName);
    }
}
