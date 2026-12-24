package com.triumphinteractive.testgate.core.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What a simple name means when only an import on demand explains it. */
class ImportOnDemandTest {

    private static final String SPOCK = "import spock.lang.*";
    private static final String JUNIT = "import org.junit.jupiter.api.*";

    /** @param classes of the project besides the edited one, {@code null} if they are not known */
    record Case(String name, String file, String base, String head, List<String> classes, boolean allowed) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static Case rows(String name, String imports, List<String> classes, boolean allowed) {
        String spec = "package p\n" + imports + "\nclass ASpec extends Specification {\ndef \"x\"() {\nexpect: a\nwhere:\na | b\n1 | 2\n%s}\n}";
        return new Case(name, "ASpec.groovy", spec.formatted(""), spec.formatted("3 | 4\n"), classes, allowed);
    }

    private static Case feature(String name, String imports, String annotation, List<String> classes, boolean allowed) {
        String spec = "package p\nimport spock.lang.Specification\n" + imports
                + "\nclass ASpec extends Specification {\ndef \"x\"() { expect: 1 }\n%s}";
        return new Case(name, "ASpec.groovy", spec.formatted(""),
                spec.formatted(annotation + " def \"y z\"() { expect: 1 }\n"), classes, allowed);
    }

    private static Case java(String name, String imports, String annotation, List<String> classes, boolean allowed) {
        String test = "package p;\n" + imports.replace("\n", ";\n") + ";\nclass ATest {\n@Test void x() { }\n%s}";
        return new Case(name, "ATest.java", test.formatted(""), test.formatted("@Test " + annotation + " void y() { }\n"),
                classes, allowed);
    }

    static List<Case> cases() {
        String unrolled = "package p\nimport spock.lang.*\nclass ASpec extends Specification {\n@Unroll def \"x\"() {\nexpect: a\n"
                + "where:\na | b\n1 | 2\n%s}\n}";
        String nested = "package p\nimport spock.lang.*\nclass ASpec extends Specification {\ndef \"x\"() { expect: 1 }\n%s}";
        String more = "static class More extends Specification { def \"y\"() { expect: 1 } }\n";
        return List.of(
                rows("rows", SPOCK, List.of("p.Order", "q.Specification"), true),
                rows("rows without a view of the project", SPOCK, null, false),
                rows("rows next to a class of the package", SPOCK, List.of("p.Specification"), false),
                rows("rows next to an inherited member class", SPOCK, List.of("q.Base$Specification"), false),
                rows("rows with a project package", SPOCK + "\nimport q.*", List.of("q.Order"), true),
                rows("rows with a project package that has the class", "import q.*\n" + SPOCK, List.of("q.Specification"), false),
                rows("rows with a library package", SPOCK + "\nimport lib.*", List.of("q.Order"), false),
                rows("rows with members of a project class", SPOCK + "\nimport static q.Order.*", List.of("q.Order"), true),
                rows("rows with members of a library class", SPOCK + "\nimport static lib.All.*", List.of("q.Order"), false),
                rows("rows with a module", SPOCK + "\nimport module java.base", List.of("q.Order"), false),
                rows("rows with a single import", "import spock.lang.Specification", List.of("p.Specification"), true),
                rows("rows with a project class behind the single import", "import spock.lang.Specification",
                        List.of("spock.lang.Specification"), false),
                rows("rows without an import", "", List.of("p.Order"), false),
                new Case("rows of a feature with an annotation", "ASpec.groovy", unrolled.formatted(""), unrolled.formatted("3 | 4\n"),
                        List.of("p.Order"), true),
                new Case("rows of a feature with an annotation of the package", "ASpec.groovy", unrolled.formatted(""),
                        unrolled.formatted("3 | 4\n"), List.of("p.Unroll"), false),
                new Case("nested specification", "ASpec.groovy", nested.formatted(""), nested.formatted(more), List.of("p.Order"), true),
                new Case("nested specification next to a class of the package", "ASpec.groovy", nested.formatted(""),
                        nested.formatted(more), List.of("p.Specification"), false),
                new Case("class in the default package", "ASpec.groovy", unrolled.formatted("").replace("package p\n", ""),
                        unrolled.formatted("3 | 4\n").replace("package p\n", ""), List.of("Specification"), false),
                feature("Spock annotation", SPOCK, "@Issue('1')", List.of("p.Order"), true),
                feature("Spock annotation without a view of the project", SPOCK, "@Issue('1')", null, true),
                feature("Spock annotation of the package", SPOCK, "@Issue('1')", List.of("p.Issue"), false),
                feature("Spock annotation as an inherited member", SPOCK, "@Issue('1')", List.of("q.Base$Issue"), false),
                feature("Spock annotation with a library package", SPOCK + "\nimport lib.*", "@Issue('1')", List.of("p.Order"), false),
                feature("Spock annotation that two packages have", SPOCK + "\n" + JUNIT, "@Tag('1')", List.of("p.Order"), false),
                feature("Spock annotation with a single import", "import spock.lang.Issue", "@Issue('1')", List.of("p.Issue"), true),
                feature("Java annotation in Groovy", SPOCK, "@SuppressWarnings('x')", List.of("p.Order"), true),
                feature("Java annotation of the package in Groovy", SPOCK, "@SuppressWarnings('x')", List.of("p.SuppressWarnings"), false),
                feature("package hidden by a class of the package", "", "@spock.lang.Issue('1')", List.of("p.spock"), false),
                feature("package hidden by an imported class", "import q.*", "@spock.lang.Issue('1')", List.of("q.spock"), false),
                java("JUnit annotation", JUNIT, "@Disabled", List.of("p.Order"), true),
                java("JUnit annotation without a view of the project", JUNIT, "@Disabled", null, true),
                java("JUnit annotation of the package", JUNIT, "@Disabled", List.of("p.Disabled"), false),
                java("JUnit test annotation of the package", JUNIT, "", List.of("p.Test"), false),
                java("JUnit annotation as an inherited member", JUNIT, "@Disabled", List.of("q.Base$Disabled"), false),
                java("JUnit annotation with a library package, which cannot win silently", JUNIT + "\nimport java.util.*", "@Disabled",
                        List.of("p.Order"), true),
                java("JUnit annotation with a project package that has it", JUNIT + "\nimport q.*", "@Disabled", List.of("q.Disabled"), false),
                java("JUnit annotation with a single import", JUNIT + "\nimport org.junit.jupiter.api.Disabled", "@Disabled",
                        List.of("p.Disabled"), true),
                java("Java annotation of the package", JUNIT, "@SuppressWarnings(\"x\")", List.of("p.SuppressWarnings"), false),
                java("package hidden by a class of the package", JUNIT, "@org.junit.jupiter.api.Disabled", List.of("p.org"), false));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void resolves(Case test) {
        var verifier = (test.classes() == null ? TestSourceVerifiers.forFile(test.file())
                : TestSourceVerifiers.forFile(test.file(), ProjectClasses.of(test.classes()))).orElseThrow();
        var unchanged = verifier.verify(test.file(), test.base(), test.base());
        assertTrue(unchanged.appendOnly(), unchanged::reason);
        var verdict = verifier.verify(test.file(), test.base(), test.head());
        assertEquals(test.allowed(), verdict.appendOnly(), verdict.reason());
        assertFalse(!verdict.appendOnly() && verdict.reason().contains("parse"), verdict::reason);
    }
}
