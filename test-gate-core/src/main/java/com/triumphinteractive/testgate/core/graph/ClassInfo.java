package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.json.Digests;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * What the engine knows about one compiled project class. Digests ignore debug information, so that a comment or a
 * moved line is not a change.
 *
 * @param name           internal name, for example {@code com/example/OrderService$Line}
 * @param sourceFile     repository-relative source path, or {@code null} if it could not be determined
 * @param shapeDigest    digest of everything except method bodies: flags, hierarchy, annotations, fields with their
 *                       constant values, and the signatures and annotations of all methods. Compiler-generated
 *                       (synthetic) methods are not part of the shape
 * @param methodDigests  {@code name + descriptor} to a digest of the method body, for every method that has one
 * @param supertypes     internal names of the direct superclass and interfaces
 * @param annotations    internal names of the annotations on the class and its members
 * @param interfaceType  interface or annotation type
 * @param testClass      compiled from a test source set
 * @param abstractType   has the abstract flag in the class file
 * @param spockFeatures  names in Spock feature metadata, since the JVM method names are generated
 * @param concreteShapeDigest shape of an abstract class with just its abstract flag cleared, else null
 */
public record ClassInfo(
        String name,
        String sourceFile,
        String shapeDigest,
        SortedMap<String, String> methodDigests,
        SortedSet<String> supertypes,
        SortedSet<String> annotations,
        boolean interfaceType,
        boolean testClass,
        boolean abstractType,
        SortedSet<String> spockFeatures,
        String concreteShapeDigest) {

    public ClassInfo(String name, String sourceFile, String shapeDigest, SortedMap<String, String> methodDigests,
            SortedSet<String> supertypes, SortedSet<String> annotations, boolean interfaceType, boolean testClass) {
        this(name, sourceFile, shapeDigest, methodDigests, supertypes, annotations, interfaceType, testClass,
                false, new TreeSet<>(), null);
    }

    /**
     * Digest of a method that provably only holds constants which the Groovy compiler moved out of the other methods.
     * Their digests contain the values, so this method counts as absent.
     */
    public static final String GENERATED_BODY = Digests.sha256("generated constants");
}
