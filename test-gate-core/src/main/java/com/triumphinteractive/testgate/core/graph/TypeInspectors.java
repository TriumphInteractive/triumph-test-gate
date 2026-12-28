package com.triumphinteractive.testgate.core.graph;

import java.util.List;
import java.util.Set;

/**
 * Finds classes that look at the members of types without running them. A test that does so can depend on the shape of a
 * class that it never ran, and that only the types of fields connect with what it names.
 */
final class TypeInspectors {

    /** Internal names of types with their nested types, or of packages if they end with a slash. */
    private static final List<String> TYPES = List.of(
            "java/beans/Introspector",
            "java/lang/reflect/RecordComponent",
            "com/fasterxml/jackson/module/jsonSchema/",
            "com/kjetland/jackson/jsonSchema/",
            "com/github/victools/jsonschema/",
            "io/swagger/v3/core/converter/",
            "org/apache/avro/reflect/");

    private static final Set<String> METHODS = Set.of("getDeclaredFields", "getFields", "getDeclaredMethods",
            "getMethods", "getRecordComponents", "getPermittedSubclasses");

    /** Properties of Groovy without the type of the receiver. Many other types have {@code fields} and {@code methods}. */
    private static final Set<String> PROPERTIES = Set.of("declaredFields", "declaredMethods", "recordComponents",
            "permittedSubclasses");

    /** With these, code finds the closures and the anonymous classes of a type without running it. */
    private static final Set<String> NESTED = Set.of("getNestMembers", "nestMembers", "getDeclaredClasses",
            "declaredClasses");

    private TypeInspectors() {
    }

    /** A call, a property, or a text with such a name, on whatever type. */
    static boolean isNestedListing(String name) {
        return NESTED.contains(name);
    }

    /** @param named the types that the class names, see {@link ClassReaders#namedBy} */
    static boolean usedBy(ScannedClass type, Set<String> named) {
        return type.inspectsTypes || named.stream().anyMatch(name -> TYPES.stream()
                .anyMatch(inspector -> name.startsWith(inspector) && (inspector.endsWith("/")
                        || name.length() == inspector.length() || name.charAt(inspector.length()) == '$')));
    }

    /** A call or a method reference with a static type. */
    static boolean isInspection(String owner, String method) {
        return owner.equals("java/lang/Class") && METHODS.contains(method);
    }

    /** The name in a dynamic call or property of Groovy, or a text: a method pointer, a spread call, or reflection. */
    static boolean isInspectionName(String name) {
        return METHODS.contains(name) || PROPERTIES.contains(name);
    }
}
