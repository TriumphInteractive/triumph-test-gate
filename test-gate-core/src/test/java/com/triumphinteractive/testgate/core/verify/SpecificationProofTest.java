package com.triumphinteractive.testgate.core.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import groovy.lang.GroovyClassLoader;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Spock renames features, so they override nothing. In any other class they are ordinary methods. */
class SpecificationProofTest {

    private static final String QUOTED = "def \"y z\"() { expect: 1 }\n";
    private static final String IDENTIFIER = "def yz() { expect: 1 }\n";
    private static final String ROW = "class A extends %s {\ndef \"x\"() {\nexpect: a\nwhere:\na | b\n1 | 2\n%s}\n}";

    /** @param specifications classes that Spock compiled, {@code null} if that is not known */
    record Case(String name, String base, String head, List<String> specifications, boolean allowed) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static Case add(String name, String prefix, String type, String member, List<String> specifications,
            boolean allowed) {
        String source = prefix + type + " {\ndef \"x\"() { expect: 1 }\n%s}";
        return new Case(name, source.formatted(""), source.formatted(member), specifications, allowed);
    }

    static List<Case> cases() {
        String custom = "class A extends BaseSpec";
        String direct = "class A extends spock.lang.Specification";
        String nested = "static class More extends BaseSpec { def \"y\"() { expect: 1 } }\n";
        String wildcards = "import spock.lang.*\nimport lib.*\n";
        String faked = "import org.spockframework.runtime.model.SpecMetadata\n@SpecMetadata\n";
        return List.of(
                add("quoted feature with an unknown base class", "", custom, QUOTED, null, false),
                add("identifier feature with an unknown base class", "", custom, IDENTIFIER, null, false),
                add("quoted feature with a base class that is no specification", "", custom, QUOTED, List.of(), false),
                add("quoted feature with a compiled base class", "", custom, QUOTED, List.of("A"), true),
                add("identifier feature with a compiled base class", "", custom, IDENTIFIER, List.of("A"), true),
                add("quoted feature in a package", "package p\n", custom, QUOTED, List.of("p.A"), true),
                add("quoted feature while only another class is a specification", "package p\n", custom, QUOTED, List.of("A", "p.B"), false),
                add("quoted feature of a direct specification", "", direct, QUOTED, null, true),
                add("feature of a direct specification that Spock did not compile", "", direct, QUOTED, List.of(), false),
                add("feature next to a library import, compiled by Spock", wildcards, "class A extends Specification", QUOTED,
                        List.of("A"), true),
                add("feature with an annotation that Spock did not write", faked, custom, QUOTED, List.of("A"), false),
                add("feature with a qualified annotation that Spock did not write", "@org.spockframework.runtime.model.SpecMetadata ",
                        custom, QUOTED, List.of("A"), false),
                add("fixture with a compiled base class", "", custom, "def setup() { expect: 1 }\n", List.of("A"), false),
                add("feature without a condition, which Spock renames too", "", custom, "def \"y z\"() { given: 1 }\n", List.of("A"), true),
                add("nested specification with a compiled base class", "", custom, nested, List.of("A", "A$More"), true),
                add("nested class that is no specification", "", custom, nested, List.of("A"), false),
                new Case("rows with a compiled base class", ROW.formatted("BaseSpec", ""), ROW.formatted("BaseSpec", "3 | 4\n"),
                        List.of("A"), true),
                new Case("rows with a base class that is no specification", ROW.formatted("BaseSpec", ""),
                        ROW.formatted("BaseSpec", "3 | 4\n"), List.of(), false),
                new Case("test with a base class of the project", "class A extends Base { }",
                        "class A extends Base { @org.junit.jupiter.api.Test void \"y z\"() { } }", List.of(), false));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void provesSpecification(Case test) {
        List<String> classes = List.of("A", "p.A", "A$More", "p.B", "Base", "BaseSpec", "p.BaseSpec");
        var verifier = new GroovyTestSourceVerifier(test.specifications() == null ? null
                : ProjectClasses.of(classes, test.specifications()));
        assertEquals("", verifier.verify("A.groovy", test.base(), test.base()).reason());
        var verdict = verifier.verify("A.groovy", test.base(), test.head());
        assertEquals(test.allowed(), verdict.appendOnly(), verdict.reason());
        assertFalse(!verdict.appendOnly() && verdict.reason().contains("parse"), verdict::reason);
    }

    @Test
    void quotedMethodWithAFeatureLabelThatOverridesAnInheritedHelperIsRejected() throws Exception {
        String before = "package p\nclass ChildTest extends Checks {\n}\n";
        String after = "package p\nclass ChildTest extends Checks {\nvoid 'check value'() { expect: true }\n}\n";
        assertInstanceOf(AssertionError.class,
                assertThrows(InvocationTargetException.class, () -> runInheritedTest(before)).getCause());
        runInheritedTest(after);
        List<String> classes = List.of("p.Checks", "p.ChildTest");
        for (ProjectClasses project : new ProjectClasses[] {null, ProjectClasses.of(classes), ProjectClasses.of(classes, List.of())}) {
            var verdict = new GroovyTestSourceVerifier(project).verify("ChildTest.groovy", before, after);
            assertFalse(verdict.appendOnly());
        }
    }

    private void runInheritedTest(String child) throws Exception {
        try (var loader = new GroovyClassLoader(getClass().getClassLoader())) {
            loader.parseClass("""
                    package p
                    abstract class Checks {
                        void inheritedTest() { 'check value'() }
                        void 'check value'() { assert false }
                    }
                    """, "Checks.groovy");
            Class<?> type = loader.parseClass(child, "ChildTest.groovy");
            type.getMethod("inheritedTest").invoke(type.getConstructor().newInstance());
        }
    }
}
