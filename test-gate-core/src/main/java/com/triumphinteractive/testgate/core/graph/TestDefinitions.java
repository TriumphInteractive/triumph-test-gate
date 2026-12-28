package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.json.Digests;
import java.util.Collections;
import java.util.Objects;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.objectweb.asm.Opcodes;

/** One source compiled into several test outputs. Keep changes of shape separate from changes of each body. */
final class TestDefinitions {

    private TestDefinitions() {
    }

    static ClassInfo combine(ClassInfo first, SortedMap<String, ScannedClass> definitions) {
        SortedSet<String> supertypes = new TreeSet<>();
        SortedSet<String> annotations = new TreeSet<>();
        SortedSet<String> features = new TreeSet<>();
        SortedSet<String> fields = new TreeSet<>();
        SortedMap<String, String> methods = new TreeMap<>();
        boolean abstractType = true;
        boolean interfaceType = false;
        for (ScannedClass type : definitions.values()) {
            if (type.superName != null) {
                supertypes.add(type.superName);
            }
            supertypes.addAll(type.interfaces);
            annotations.addAll(type.annotations);
            features.addAll(type.spockFeatures);
            fields.addAll(type.fields);
            methods.putAll(type.methodDigests);
            abstractType &= (type.access & Opcodes.ACC_ABSTRACT) != 0;
            interfaceType |= (type.access & Opcodes.ACC_INTERFACE) != 0;
        }
        methods.replaceAll((key, value) -> digest(definitions, type -> type.methodDigests.get(key)));
        return new ClassInfo(first.name(), first.sourceFile(), digest(definitions, type -> type.shapeDigest),
                Collections.unmodifiableSortedMap(methods), Collections.unmodifiableSortedSet(supertypes),
                Collections.unmodifiableSortedSet(annotations), interfaceType, true, abstractType,
                Collections.unmodifiableSortedSet(features),
                abstractType ? digest(definitions, type -> type.concreteShapeDigest) : null,
                Collections.unmodifiableSortedSet(fields),
                definitions.values().stream().anyMatch(type -> type.memberDigest() == null) ? null
                        : digest(definitions, ScannedClass::memberDigest));
    }

    /** The output labels make a swap visible. A missing method participates too. */
    private static String digest(SortedMap<String, ScannedClass> definitions, Function<ScannedClass, String> get) {
        String first = get.apply(definitions.get(definitions.firstKey()));
        if (definitions.values().stream().allMatch(type -> Objects.equals(first, get.apply(type)))) {
            return first;
        }
        StringBuilder group = new StringBuilder();
        definitions.forEach((output, type) -> group.append(output.length()).append(':').append(output)
                .append(':').append(get.apply(type)).append('\n'));
        return Digests.sha256(group.toString());
    }
}
