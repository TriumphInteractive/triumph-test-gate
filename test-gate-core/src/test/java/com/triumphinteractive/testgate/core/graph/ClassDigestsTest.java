package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.SortedMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

class ClassDigestsTest {

    @TempDir
    Path directory;
    private int builds;

    private SortedMap<String, ClassInfo> java(String... sources) throws IOException {
        return build("java", sources);
    }

    private SortedMap<String, ClassInfo> groovy(String... sources) throws IOException {
        return build("groovy", sources);
    }

    /** Each source is the body of a compilation unit in package p; the file is named after its first class. */
    private SortedMap<String, ClassInfo> build(String language, String... sources) throws IOException {
        TestProject project = new TestProject(directory.resolve("build" + builds++));
        for (String source : sources) {
            String name = source.replaceFirst("(?s).*?\\b(?:class|interface|enum) (\\w+).*", "$1");
            project.write("src/main/" + language + "/p/" + name + "." + language, "package p;\n" + source);
        }
        return project.compile("-parameters").graph().classes();
    }

    private static String method(SortedMap<String, ClassInfo> classes, String name, String method) {
        Map<String, String> digests = classes.get(name).methodDigests();
        return digests.entrySet().stream().filter(entry -> entry.getKey().startsWith(method + "(")).findFirst()
                .orElseThrow(() -> new AssertionError(method + " not in " + digests.keySet())).getValue();
    }

    @Test
    void commentsAndLineBreaksChangeNothing() throws IOException {
        assertEquals(
                java("class A { int f(int a) { for (int i = 0; i < a; i++) { a += i; } Runnable r = () -> f(1); return a; } }"),
                java("/** Doc. */\n\nclass A {\n // x\n int f(int a) {\n for (int i = 0;\n i < a; i++) { a += i; }\n"
                        + " Runnable r = () ->\n f(1);\n return a; } }"));
        assertEquals(
                groovy("class A { def f(a) { a.each { x -> x.go() + 5L }; 'b' } }"),
                groovy("/* x */\n\nclass A {\n // y\n def f(a) {\n a.each { x ->\n x.go() + 5L }\n // z\n 'b' } }"));
    }

    @Test
    void localVariableNamesChangeNothing() throws IOException {
        assertEquals(java("class A { int f() { int a = hashCode(); return a; } }"),
                java("class A { int f() { int b = hashCode(); return b; } }"));
    }

    @Test
    void inlinedConstantChangesTheConsumer() throws IOException {
        for (String language : new String[] {"java", "groovy"}) {
            String consumer = "class User { @groovy.transform.CompileStatic String f() { return Constants.NAME; } }";
            if (language.equals("java")) {
                consumer = consumer.replace("@groovy.transform.CompileStatic ", "");
                var before = java("class Constants { static final String NAME = \"a\"; }", consumer);
                var after = java("class Constants { static final String NAME = \"b\"; }", consumer);
                assertNotEquals(before.get("p/Constants").shapeDigest(), after.get("p/Constants").shapeDigest());
                assertEquals(before.get("p/User").shapeDigest(), after.get("p/User").shapeDigest());
                assertNotEquals(method(before, "p/User", "f"), method(after, "p/User", "f"));
            } else {
                // Groovy reads the field at run time: the typed edge covers the consumer.
                assertNotEquals(
                        groovy("class Constants { public static final String NAME = 'a' }", consumer).get("p/Constants"),
                        groovy("class Constants { public static final String NAME = 'b' }", consumer).get("p/Constants"));
            }
        }
    }

    @Test
    void bodyAndShapeAreSeparate() throws IOException {
        var before = java("class A { int f() { return 1; } int g() { return 1; } }");
        var body = java("class A { int f() { return 2; } int g() { return 1; } }");
        assertEquals(before.get("p/A").shapeDigest(), body.get("p/A").shapeDigest());
        assertNotEquals(method(before, "p/A", "f"), method(body, "p/A", "f"));
        assertEquals(method(before, "p/A", "g"), method(body, "p/A", "g"));

        for (String changed : new String[] {
            "class A { public int f() { return 1; } int g() { return 1; } }",
            "class A { @Deprecated int f() { return 1; } int g() { return 1; } }",
            "class A { int x; int f() { return 1; } int g() { return 1; } }",
            "class A implements Cloneable { int f() { return 1; } int g() { return 1; } }",
            "class A { int f() { return 1; } int g() { return 1; } class B { } }"}) {
            assertNotEquals(before.get("p/A").shapeDigest(), java(changed).get("p/A").shapeDigest(), changed);
        }
        assertNotEquals(java("class A { void f(int a) { } }"), java("class A { void f(int b) { } }"));
    }

    @Test
    void lambdaBodyIsPartOfItsCreatorButNotOfTheShape() throws IOException {
        var before = java("class A { Object f() { return (Runnable) () -> g(1); } void g(int i) { } }");
        var changed = java("class A { Object f() { return (Runnable) () -> g(2); } void g(int i) { } }");
        var added = java("class A { Object f() { Runnable r = () -> g(1); return (Runnable) () -> g(1); } void g(int i) { } }");
        assertTrue(before.get("p/A").methodDigests().containsKey("lambda$f$0()V"));
        assertNotEquals(method(before, "p/A", "f"), method(changed, "p/A", "f"));
        assertEquals(before.get("p/A").shapeDigest(), changed.get("p/A").shapeDigest());
        assertEquals(before.get("p/A").shapeDigest(), added.get("p/A").shapeDigest());
    }

    @Test
    void renumberedLambdasNeitherHideNorInventAChange() throws IOException {
        String tail = " Object f() { return (Runnable) () -> g(1); } Object h() { return (Runnable) () -> g(2); } void g(int i) { } }";
        var before = java("class A { void a() { }" + tail);
        var shifted = java("class A { void a() { Runnable r = () -> g(9); }" + tail);
        assertEquals(method(before, "p/A", "f"), method(shifted, "p/A", "f"));
        assertEquals(method(before, "p/A", "h"), method(shifted, "p/A", "h"));

        // One number keeps its body, so a comparison by number alone would miss the edit. Which one depends on javac.
        String two = "Object f() { Runnable r = () -> g(1); return (Runnable) () -> g(%d); } void g(int i) { } }";
        var base = java("class A { void a() { } " + two.formatted(1));
        var head = java("class A { void a() { Runnable r = () -> g(9); } " + two.formatted(3));
        var baseDigests = base.get("p/A").methodDigests();
        assertTrue(head.get("p/A").methodDigests().entrySet().stream()
                .anyMatch(e -> e.getKey().startsWith("lambda$f$") && e.getValue().equals(baseDigests.get(e.getKey()))));
        assertNotEquals(method(base, "p/A", "f"), method(head, "p/A", "f"));
    }

    @Test
    void callOfASyntheticMethodContainsItsBody() throws IOException {
        assertEquals(callerOfSynthetic(1), callerOfSynthetic(1));
        assertNotEquals(callerOfSynthetic(1), callerOfSynthetic(2));
    }

    private String callerOfSynthetic(int result) {
        ClassNode node = new ClassNode();
        node.visit(Opcodes.V21, 0, "p/A", null, "java/lang/Object", null);
        MethodVisitor synthetic = node.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "s", "()I", null, null);
        synthetic.visitIntInsn(Opcodes.BIPUSH, result);
        synthetic.visitInsn(Opcodes.IRETURN);
        MethodVisitor caller = node.visitMethod(Opcodes.ACC_STATIC, "f", "()I", null, null);
        caller.visitMethodInsn(Opcodes.INVOKESTATIC, "p/A", "s", "()I", false);
        caller.visitInsn(Opcodes.IRETURN);
        return new ClassDigests(node).methods().get("f()I");
    }

    @Test
    void recursiveLambdaTerminates() throws IOException {
        String source = "class A { static Runnable r; void f() { r = () -> { Runnable s = () -> { r.run(); f(); }; s.run(); }; } }";
        assertEquals(java(source), java(source));
    }

    @Test
    void groovyClosuresAndLiteralsAreDigested() throws IOException {
        var before = groovy("class A { def f(x) { x.each { it.go() }; x * 5L } }");
        var closure = groovy("class A { def f(x) { x.each { it.stop() }; x * 5L } }");
        var literal = groovy("class A { def f(x) { x.each { it.go() }; x * 6L } }");
        assertEquals(before.get("p/A"), closure.get("p/A"));
        assertNotEquals(before.get("p/A$_f_closure1"), closure.get("p/A$_f_closure1"));
        assertNotEquals(method(before, "p/A", "f"), method(literal, "p/A", "f"));
        assertNotEquals(method(groovy("class A { def f(x) { x.go() } }"), "p/A", "f"),
                method(groovy("class A { def f(x) { x.stop() } }"), "p/A", "f"));
    }

    @Test
    void buildTimeOfAPrecompiledViewIsIgnored() throws IOException {
        String view = "class gsp_a { public static final long LAST_MODIFIED = %dL; def run() { %d } }";
        assertEquals(groovy(view.formatted(1700000000001L, 1)), groovy(view.formatted(1700000000002L, 1)));
        assertNotEquals(groovy(view.formatted(1700000000001L, 1)), groovy(view.formatted(1700000000001L, 2)));
        assertFalse(groovy(view.replace("gsp_a", "A").formatted(1700000000001L, 1))
                .equals(groovy(view.replace("gsp_a", "A").formatted(1700000000002L, 1))));
    }
}
