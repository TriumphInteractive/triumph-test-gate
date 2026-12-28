package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.json.Digests;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * What the engine knows about one compiled project class. Digests ignore debug information, so that a comment or a
 * moved line is not a change.
 *
 * @param name           internal name, for example {@code com/example/OrderService$Line}
 * @param sourceFile     repository-relative source path, or {@code null} if it could not be determined
 * @param shapeDigest    digest of everything except method bodies: flags, hierarchy, annotations, fields with their
 *                       constant values, and the signatures and annotations of all methods. Compiler-generated
 *                       (synthetic) methods are not part of the shape, and neither are private ones without
 *                       annotations that only the class itself can call
 * @param methodDigests  {@code name + descriptor} to a digest of the method body, for every method that has one
 * @param supertypes     internal names of the direct superclass and interfaces
 * @param annotations    internal names of the annotations on the class and its members
 * @param interfaceType  interface or annotation type
 * @param testClass      compiled from a test source set
 * @param abstractType   has the abstract flag in the class file
 * @param spockFeatures  names in Spock feature metadata, since the JVM method names are generated
 * @param fields         field names for engines that report a field as a test
 * @param concreteShapeDigest shape of an abstract class with just its abstract flag cleared, else null
 * @param memberDigest   digest of everything that reflection shows of the members: all fields and methods without their
 *                       bodies, also the private ones and those of the compiler, which the shape leaves out. Null if it is
 *                       not known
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
        String concreteShapeDigest,
        SortedSet<String> fields,
        String memberDigest) {

    /** Without a digest of the members. */
    public ClassInfo(String name, String sourceFile, String shapeDigest, SortedMap<String, String> methodDigests,
            SortedSet<String> supertypes, SortedSet<String> annotations, boolean interfaceType, boolean testClass,
            boolean abstractType, SortedSet<String> spockFeatures, String concreteShapeDigest,
            SortedSet<String> fields) {
        this(name, sourceFile, shapeDigest, methodDigests, supertypes, annotations, interfaceType, testClass,
                abstractType, spockFeatures, concreteShapeDigest, fields, null);
    }

    /**
     * Digest of a method that provably only holds constants which the Groovy compiler moved out of the other methods.
     * Their digests contain the values, so this method counts as absent.
     */
    public static final String GENERATED_BODY = Digests.sha256("generated constants");
}
