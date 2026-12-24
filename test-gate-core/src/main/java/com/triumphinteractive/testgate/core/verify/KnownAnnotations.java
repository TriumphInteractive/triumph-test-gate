package com.triumphinteractive.testgate.core.verify;

import java.util.List;
import java.util.Set;

/** Annotations with a known effect. Everything else may hold an extension that reaches other tests. */
final class KnownAnnotations {

    static final String NESTED = "org.junit.jupiter.api.Nested";
    static final String SPECIFICATION = "spock.lang.Specification";

    /** Turn a method into a JUnit test. */
    private static final Set<String> TESTS = Set.of(
            "org.junit.Test",
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.jupiter.api.TestTemplate",
            "org.junit.jupiter.params.ParameterizedTest");

    /** Affect only the test they are on. */
    private static final Set<String> TEST_SCOPED = Set.of(
            "java.lang.Deprecated",
            "java.lang.SafeVarargs",
            "java.lang.SuppressWarnings",
            "org.junit.Ignore",
            "org.junit.jupiter.api.Disabled",
            "org.junit.jupiter.api.DisplayName",
            "org.junit.jupiter.api.Tag",
            "org.junit.jupiter.api.Tags",
            "org.junit.jupiter.api.Timeout",
            "spock.lang.FailsWith",
            "spock.lang.Ignore",
            "spock.lang.IgnoreIf",
            "spock.lang.Issue",
            "spock.lang.PendingFeature",
            "spock.lang.PendingFeatureIf",
            "spock.lang.Requires",
            "spock.lang.Retry",
            "spock.lang.Rollup",
            "spock.lang.See",
            "spock.lang.Tag",
            "spock.lang.Timeout",
            "spock.lang.Unroll",
            "spock.util.environment.RestoreSystemProperties",
            "spock.util.mop.ConfineMetaClassChanges");

    private static final Set<String> TEST_SCOPED_PACKAGES = Set.of(
            "org.junit.jupiter.api.condition",
            "org.junit.jupiter.params.aggregator",
            "org.junit.jupiter.params.converter",
            "org.junit.jupiter.params.provider");

    /**
     * Affect only the class they are on and what it contains. JUnit creates orderers and display name generators during
     * discovery, before any test, so their annotations are not here.
     */
    private static final Set<String> TYPE_SCOPED = Set.of(
            NESTED,
            "org.junit.jupiter.api.TestInstance",
            "spock.lang.Narrative",
            "spock.lang.Stepwise",
            "spock.lang.Subject",
            "spock.lang.Title");

    /** Harmless on the members of a new nested test class. */
    private static final Set<String> INSIDE_NEW_TYPE = Set.of(
            "groovy.transform.RecordType",
            "java.lang.FunctionalInterface",
            "java.lang.Override",
            "org.junit.jupiter.api.AfterAll",
            "org.junit.jupiter.api.AfterEach",
            "org.junit.jupiter.api.BeforeAll",
            "org.junit.jupiter.api.BeforeEach",
            "org.junit.jupiter.api.Order",
            "org.junit.jupiter.api.io.TempDir",
            "spock.lang.AutoCleanup",
            "spock.lang.Shared",
            "spock.lang.TempDir");

    /** The verdict of a data-driven feature with one of these stays the same for existing rows. */
    private static final Set<String> ROW_NEUTRAL = Set.of(
            "java.lang.SuppressWarnings",
            "spock.lang.Issue",
            "spock.lang.Rollup",
            "spock.lang.See",
            "spock.lang.Tag",
            "spock.lang.Unroll");

    private static final Set<String> ORDERED = Set.of("FixMethodOrder", "TestMethodOrder", "Stepwise");

    private KnownAnnotations() {
    }

    static boolean isTest(String name) {
        return TESTS.contains(name);
    }

    static boolean isAllowedOnTest(String name) {
        return isTest(name) || isTestScoped(name);
    }

    static boolean isAllowedOnType(String name) {
        return isTestScoped(name) || TYPE_SCOPED.contains(name);
    }

    /** For annotations at any depth of an addition: a compiler plugin or an extension could be behind an unknown one. */
    static boolean isAllowedInside(String name) {
        return isAllowedOnTest(name) || isAllowedOnType(name) || INSIDE_NEW_TYPE.contains(name);
    }

    static boolean isRowNeutral(String name) {
        return ROW_NEUTRAL.contains(name);
    }

    /** Compares the simple name, so an annotation that cannot be resolved counts too. */
    static boolean fixesMethodOrder(String name) {
        return ORDERED.contains(simpleName(name));
    }

    static boolean fixesClassOrder(String name) {
        return simpleName(name).equals("TestClassOrder");
    }

    static boolean isKnown(String name) {
        return isAllowedInside(name) || name.equals(SPECIFICATION);
    }

    /** Resolves a simple name that no single-type import and no declaration of the file explains. */
    static String resolveOnDemand(String simpleName, List<String> packages) {
        if (isKnown("java.lang." + simpleName)) {
            return "java.lang." + simpleName;
        }
        return packages.stream().map(prefix -> prefix + "." + simpleName).filter(KnownAnnotations::isKnown)
                .findFirst().orElse(simpleName);
    }

    /** Also of a name that {@link NameResolution} marked as unknown. */
    static String simpleName(String name) {
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf(' ')) + 1);
    }

    private static boolean isTestScoped(String name) {
        int dot = name.lastIndexOf('.');
        return TEST_SCOPED.contains(name) || dot > 0 && TEST_SCOPED_PACKAGES.contains(name.substring(0, dot));
    }
}
