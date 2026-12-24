package com.triumphinteractive.testgate.core.verify;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSourceVerifiersTest {

    @ParameterizedTest
    @CsvSource({"src/test/java/a/FooTest.java,java", "src/test/groovy/a/FooSpec.groovy,groovy", "a\\B.GROOVY,groovy"})
    void findsVerifierByExtension(String path, String extension) {
        assertEquals(extension, TestSourceVerifiers.forFile(path).orElseThrow().extension());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/FooTest.kt", "a/Foo.scala", "a/FooSpec.gvy", "a.java/README", "groovy", "a/java", "", "a."})
    void doesNotGuessOtherLanguages(String path) {
        assertTrue(TestSourceVerifiers.forFile(path).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "groovy"})
    void rejectsSourceThatDoesNotParseOnEitherSide(String extension) {
        var verifier = TestSourceVerifiers.forFile("A." + extension).orElseThrow();
        String good = "class A { void a() { int b = 1; } }";
        for (String bad : new String[] {"class A {", "class A { void a() { int b = ; } }", "}", "class A { \"", "\u0000"}) {
            var brokenHead = verifier.verify("A." + extension, good, bad);
            assertFalse(brokenHead.appendOnly());
            assertTrue(brokenHead.reason().startsWith("head source does not parse: "), brokenHead::reason);
            var brokenBase = verifier.verify("A." + extension, bad, good);
            assertTrue(brokenBase.reason().startsWith("base source does not parse: "), brokenBase::reason);
            assertFalse(verifier.verify("A." + extension, bad, bad).appendOnly());
        }
        assertEquals("head source is missing", verifier.verify("A." + extension, good, null).reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "groovy"})
    void survivesDeepNesting(String extension) {
        var verifier = TestSourceVerifiers.forFile("A." + extension).orElseThrow();
        String good = "class A { void a() { int b = 1; } }";
        String[] deep = {"(".repeat(50_000) + "1" + ")".repeat(50_000),
                "1" + " + 1".repeat(100_000), "a" + ".a".repeat(100_000), "a" + ".a()".repeat(50_000)};
        for (String expression : deep) {
            String source = "class A { void a() { int b = " + expression + "; } }";
            assertFalse(verifier.verify("A", good, source).appendOnly());
            assertFalse(verifier.verify("A", source, good).appendOnly());
        }
        assertTrue(verifier.verify("A", good, good).appendOnly(), "still works after a stack overflow");
    }

    @Test
    void lineEndingsAndByteOrderMarkAreFormatting() {
        String java = "class A {\n    String a = \"\"\"\n        x\n        y\"\"\";\n}\n";
        String groovy = "class A {\n    String a = '''\n        x\n        y'''\n}\n";
        assertTrue(new JavaTestSourceVerifier().verify("A", java, "\uFEFF" + java.replace("\n", "\r\n")).appendOnly());
        assertTrue(new GroovyTestSourceVerifier().verify("A", groovy, "\uFEFF" + groovy.replace("\n", "\r\n")).appendOnly());
    }
}
