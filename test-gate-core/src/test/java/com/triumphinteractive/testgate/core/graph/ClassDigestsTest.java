package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

class ClassDigestsTest {

    @TempDir
    Path directory;
    private int builds;
    private boolean classicCallSites;

    private SortedMap<String, ClassInfo> java(String... sources) throws IOException {
        return build("java", sources);
    }

    private SortedMap<String, ClassInfo> groovy(String... sources) throws IOException {
        return build("groovy", sources);
    }

    /** Each source is the body of a compilation unit in package p; the file is named after its first class. */
    private SortedMap<String, ClassInfo> build(String language, String... sources) throws IOException {
        TestProject project = new TestProject(directory.resolve("build" + builds++));
        project.classicCallSites = classicCallSites;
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
    void classicCallSitesAreDigestedByName() throws IOException {
        classicCallSites = true;
        String source = "class A { static log = 'a'.size(); def first(x) { %s }"
                + "; def second(x) { x.b(x.name).c() }; def third(x) { x.each { it.d() } } }";
        var before = groovy(source.formatted("x.a()"));
        assertTrue(before.get("p/A").methodDigests().keySet().stream().anyMatch(key -> key.startsWith("$createCallSiteArray_")),
                "compiled with classic call sites");

        assertEquals(Set.of("first(Ljava/lang/Object;)Ljava/lang/Object;"),
                changedMethods(before, groovy(source.formatted("x.z()"))), "another name at the same index");
        assertEquals(Set.of("first(Ljava/lang/Object;)Ljava/lang/Object;"),
                changedMethods(before, groovy(source.formatted("x.a().y()"))), "one more call shifts the indexes");
        assertEquals(Set.of("first(Ljava/lang/Object;)Ljava/lang/Object;"),
                changedMethods(before, groovy(source.formatted("x"))), "one call less");
        assertNotEquals(method(groovy("class A { def f(x) { x.a(x.b()) } }"), "p/A", "f"),
                method(groovy("class A { def f(x) { x.b(x.a()) } }"), "p/A", "f"));
    }

    @Test
    void numberLiteralsAreDigestedByValue() throws IOException {
        for (boolean classic : new boolean[] {false, true}) {
            classicCallSites = classic;
            String source = "class A { def first(x) { x * %s }; def second(x) { x + 7L + 2.5 } }";
            var before = groovy(source.formatted("5L"));
            for (String changed : new String[] {"6L", "5L * 9L", "1.5"}) {
                assertEquals(Set.of("first(Ljava/lang/Object;)Ljava/lang/Object;"),
                        changedMethods(before, groovy(source.formatted(changed))), changed);
            }
        }
    }

    /** Groovy adds a static initializer to a class with its first number literal, and drops it with the last one. */
    @Test
    void initializerOfNumberLiteralsIsNotAChange() throws IOException {
        for (boolean classic : new boolean[] {false, true}) {
            classicCallSites = classic;
            String without = "class A { def f(x) { x } }";
            for (String literal : new String[] {"5L", "2.5G", "7G"}) {
                ClassInfo before = groovy(without).get("p/A");
                ClassInfo after = groovy(without.replace("{ x }", "{ x * " + literal + " }")).get("p/A");
                assertEquals(before.shapeDigest(), after.shapeDigest(), literal);
                assertEquals(ClassInfo.GENERATED_BODY, after.methodDigests().get("<clinit>()V"), literal);
                assertEquals(ClassInfo.GENERATED_BODY, after.methodDigests().get("__$swapInit()V"), literal);
            }
            for (String member : new String[] {"static { println 1 }", "static int n = 3", "static n = 5L",
                    "static Object o = new Object()", "static final BigDecimal N = 3.5G"}) {
                String source = "class A { " + member + "; def f(x) { x } }";
                String digest = groovy(source).get("p/A").methodDigests().get("<clinit>()V");
                assertNotEquals(ClassInfo.GENERATED_BODY, digest, member);
                assertNotEquals(groovy(without).get("p/A").shapeDigest(), groovy(source).get("p/A").shapeDigest(), member);
                if (!classic) {
                    assertEquals(digest, groovy(source.replace("{ x }", "{ x * 9L }")).get("p/A").methodDigests()
                            .get("<clinit>()V"), member);
                }
            }
        }
        assertNotEquals(ClassInfo.GENERATED_BODY,
                java("class A { static int n = 3; }").get("p/A").methodDigests().get("<clinit>()V"));
        assertNotEquals(ClassInfo.GENERATED_BODY, java("class A { static void __$swapInit() { n++; } static int n; "
                + "static { __$swapInit(); } }").get("p/A").methodDigests().get("<clinit>()V"));
    }

    /** Whatever another class, a framework, or Groovy can find by its name stays in the shape. */
    @Test
    void onlyPrivateMethodsThatNobodyElseCanCallAreNoPartOfTheShape() throws IOException {
        for (String language : new String[] {"java", "groovy"}) {
            String source = "class A { int f() { return 1; }\n%s\n}";
            String shape = shape(language, source.formatted(""));
            for (String helper : List.of("private int help(int a) { return a; }", "private static int help() { return 1; }",
                    "private synchronized void help() throws java.io.IOException { }",
                    // With a parameter it is no property, whatever its name looks like.
                    "private static boolean isHelp(char a) { return true; }",
                    "private int getHelp(int a) { return a; }")) {
                assertEquals(shape, shape(language, source.formatted(helper)), helper);
            }
            for (String other : List.of("int help() { return 1; }", "protected int help() { return 1; }",
                    "@Deprecated private int help() { return 1; }", "private int help(@Deprecated int a) { return a; }",
                    "private int getHelp() { return 1; }", "private boolean isHelp() { return true; }",
                    "private void setHelp(int a) { }", "private boolean isCase(Object a) { return true; }",
                    "private Object getAt(int a) { return this; }",
                    "private Object readResolve() { return this; }", "private Object call() { return this; }",
                    "private boolean asBoolean() { return true; }", "private Object plus(Object o) { return o; }",
                    "private void init() { }", "private void beforeInsert() { }",
                    "private int help;")) {
                assertNotEquals(shape, shape(language, source.formatted(other)), other);
            }
        }
        assertNotEquals(shape("java", "class A { }"), shape("java", "class A { private native void help(); }"));
        // The compiler of Groovy accepts no private one.
        assertNotEquals(shape("java", "class A { }"),
                shape("java", "class A { private Object getProperty(String a) { return a; } }"));
        assertNotEquals(java("class A { private void help() { } }").get("p/A").methodDigests(),
                java("class A { private synchronized void help() { } }").get("p/A").methodDigests());
        String generic = "class A { private static Object help(java.util.List<%s> values) { return values; } }";
        assertNotEquals(java(generic.formatted("String")).get("p/A").methodDigests(),
                java(generic.formatted("Integer")).get("p/A").methodDigests(), "a binder reads the type argument");
    }

    private String shape(String language, String source) throws IOException {
        return build(language, source).get("p/A").shapeDigest();
    }

    private static Set<String> changedMethods(SortedMap<String, ClassInfo> before, SortedMap<String, ClassInfo> after) {
        ClassInfo old = before.get("p/A");
        ClassInfo changed = after.get("p/A");
        assertEquals(old.shapeDigest(), changed.shapeDigest());
        assertEquals(old.methodDigests().keySet(), changed.methodDigests().keySet());
        return changed.methodDigests().entrySet().stream()
                .filter(entry -> !entry.getValue().equals(old.methodDigests().get(entry.getKey())))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    @Test
    void templateFieldsOfGeneratedPagesAreIgnored() throws IOException {
        for (boolean classic : new boolean[] {false, true}) {
            classicCallSites = classic;
            var before = page("GroovyPage", "aa", 1700000000001L, "x.y = 1700000000001L");
            assertEquals(before, page("GroovyPage", "bb", 1700000000002L, "x.y = 1700000000001L"));
            assertNotEquals(before, page("GroovyPage", "aa", 1700000000001L, "x.y = 1700000000002L"),
                    "an equal number in the page is not the build time");
            assertNotEquals(page("Object", "aa", 1L, "1"), page("Object", "bb", 1L, "1"), "not a page");
            assertNotEquals(page("Object", "aa", 1L, "1"), page("Object", "aa", 2L, "1"), "not a page");
        }
    }

    /** The members that the GSP compiler generates in every page. */
    private SortedMap<String, ClassInfo> page(String superclass, String checksum, long time, String body)
            throws IOException {
        TestProject project = new TestProject(directory.resolve("build" + builds++));
        project.classicCallSites = classicCallSites;
        project.library("org/grails/gsp/GroovyPage.java",
                "package org.grails.gsp; public abstract class GroovyPage extends groovy.lang.Script { }");
        project.write("src/main/groovy/gsp_a.groovy", """
                import org.grails.gsp.GroovyPage
                class gsp_a extends %s {
                    def x
                    String getGroovyPageFileName() { '/a.gsp' }
                    Object run() { %s }
                    public static final Map JSP_TAGS = new HashMap()
                    public static final String CONTENT_TYPE = 'text/html'
                    public static final String SOURCE_CHECKSUM = "%s".toString()
                    public static final long LAST_MODIFIED = %dL
                }
                """.formatted(superclass, body, checksum, time));
        return project.compile().graph().classes();
    }
}
