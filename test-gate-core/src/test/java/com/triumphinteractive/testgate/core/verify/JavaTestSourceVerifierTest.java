package com.triumphinteractive.testgate.core.verify;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.Node;
import com.github.javaparser.metamodel.JavaParserMetaModel;
import com.github.javaparser.metamodel.PropertyMetaModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.triumphinteractive.testgate.core.verify.Edit.allowed;
import static com.triumphinteractive.testgate.core.verify.Edit.rejected;
import static com.triumphinteractive.testgate.core.verify.Edit.with;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JavaTestSourceVerifierTest {

    private static final String BASE = """
            package sample;

            import java.util.*;
            import java.time.Duration;
            import org.junit.jupiter.api.*;
            import org.junit.jupiter.params.ParameterizedTest;
            import org.junit.jupiter.params.provider.MethodSource;
            import static org.junit.jupiter.api.Assertions.*;

            @Tag("fast")
            class OrderTest {
                private static final int LIMIT = 3;
                private final Order order = new Order(LIMIT), other = null;
                private String name;

                static {
                    Registry.reset();
                }

                {
                    name = "x";
                }

                OrderTest() {
                }

                @BeforeEach
                void setUp() {
                    order.open();
                }

                @Test
                void adds() {
                    order.add(1);
                    assertEquals(1, order.total(), "only one");
                }

                @ParameterizedTest
                @MethodSource("rows")
                void counts(int value) {
                    assertTrue(value < LIMIT);
                    verifyAll(value);
                    values().forEach(this::check);
                }

                static List<Integer> values() {
                    return List.of(1, 2);
                }

                void check(Object value) {
                }

                @Nested
                class WhenClosed {
                    @Test
                    void refuses() {
                        assertThrows(IllegalStateException.class, () -> order.add(1));
                    }
                }

                enum Kind { NEW, OLD { int rank() { return 2; } }; int rank() { return 1; } }

                record Point(int x, int y) {
                    Point {
                        assert x > 0;
                    }
                }
            }
            """;

    private static final String END = "    enum Kind";
    private static final String NEW_TEST = "    @Test\n    void removes() {\n        order.remove(1);\n    }\n\n";

    private static Edit add(String name, String member) {
        return allowed(name, BASE, with(BASE, END, member + "\n" + END));
    }

    private static Edit add(String name, String member, String reason) {
        return rejected(name, BASE, with(BASE, END, member + "\n" + END), reason);
    }

    private static Edit change(String name, String from, String to, String reason) {
        return rejected(name, BASE, with(BASE, from, to), reason);
    }

    private static Edit addImport(String name, String line, String reason) {
        return new Edit(name, BASE, with(BASE, "import java.time.Duration;", "import java.time.Duration;\n" + line), reason);
    }

    static List<Edit> additions() {
        return List.of(
                allowed("comments and formatting", BASE, "// new\n" + BASE.replace("order.add(1);", "order /* now */ .add( 1 ) ;")
                        .replace("    @Test\n", "\n\n  /** Doc. */ @Test ")),
                add("test at the end", NEW_TEST),
                allowed("test at the beginning", BASE, with(BASE, "    private static final int LIMIT", NEW_TEST
                        + "    private static final int LIMIT")),
                allowed("test in a nested class", BASE, with(BASE, "        void refuses()",
                        "        void stays() { }\n\n        @Test\n        void refuses()")),
                add("several tests", NEW_TEST + "@RepeatedTest(2) public void repeats() { }\n@TestFactory List<DynamicTest> all() "
                        + "{ return List.of(); }"),
                add("fully qualified annotation", "@org.junit.jupiter.api.Test void removes() { }"),
                add("annotations that concern only the new test", "@Test @Disabled(\"later\") @Tag(\"slow\") @DisplayName(\"only\") "
                        + "@Timeout(3) @SuppressWarnings(\"ignore\") void removes() { }"),
                add("parameters and sources", "@ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = 1) "
                        + "void removes(int value) { }"),
                add("ignorable characters in strings and comments",
                        "/* a\u200Cb */ @Test void removes() { log(\"a\u200Db\\u200C\", '\u200C'); } // \\u200C"),
                add("test named like a variable", "@Test void order() { }"),
                add("nested test class", "@Nested @TestInstance(TestInstance.Lifecycle.PER_CLASS) class WhenEmpty { "
                        + "static final int LIMIT = -1; int size = 0; @BeforeEach void prepare() { } @Test void isEmpty() { } }"),
                addImport("unused type", "import sample.other.Invoice;", null),
                addImport("unused static member", "import static sample.other.Invoice.draft;", null),
                addImport("duplicate", "import java.util.*;", null),
                allowed("order of imports", BASE, with(with(BASE, "import java.time.Duration;\n", ""), "import java.util.*;",
                        "import java.time.Duration;\nimport java.util.*;")));
    }

    static List<Edit> additionsThatReachExistingTests() {
        return List.of(
                add("fixture before", "@BeforeEach void more() { }", "added method 'more' is not a test"),
                add("fixture after all", "@AfterAll static void more() { }", "added method 'more' is not a test"),
                add("test that is a fixture too", "@Test @BeforeEach void more() { }", "BeforeEach'"),
                add("helper", "void help() { }", "added method 'help' is not a test"),
                add("overload of a helper", "@Test void check(String value) { }", "overloads an existing method"),
                add("overload of a test", "@Test void adds(TestInfo info) { }", "overloads an existing method"),
                add("called by existing code", "@Test void verifyAll(int value) { }", "could be called by existing code"),
                add("named by an existing annotation", "@Test void rows() { }", "could be called by existing code"),
                add("equals", "@Test public void equals() { }", "method of Object"),
                add("finalize", "@Test protected void finalize() { }", "method of Object"),
                add("override", "@Test @Override public void removes() { }", "Override'"),
                add("unknown annotation", "@Test @OnlyThis void removes() { }", "'OnlyThis', which can affect other tests"),
                add("order", "@Test @Order(1) void removes() { }", "Order'"),
                add("extension", "@Test @org.junit.jupiter.api.extension.ExtendWith(X.class) void removes() { }", "ExtendWith"),
                add("private test", "@Test private void removes() { }", "modifiers"),
                add("static test", "@Test static void removes() { }", "modifiers"),
                add("field with initializer", "int more = Registry.mute();", "added field 'more' is not a test"),
                add("field without initializer", "int more;", "added field 'more' is not a test"),
                add("extension field", "@RegisterExtension Muted muted = new Muted();", "added field 'muted'"),
                add("static initializer", "static { Registry.mute(); }", "added static initializer"),
                add("instance initializer", "{ Registry.mute(); }", "added instance initializer"),
                add("test that orders a nested class", "@Nested @TestMethodOrder(Muting.class) class More { }", "'TestMethodOrder'"),
                add("class order", "@Nested @TestClassOrder(Muting.class) class More { }", "'TestClassOrder'"),
                add("display names", "@Nested @DisplayNameGeneration(Muting.class) class More { }", "'DisplayNameGeneration'"),
                add("order further inside", "@Nested class More { @Nested @TestMethodOrder(Muting.class) class Inner { } }",
                        "'TestMethodOrder'"),
                add("unknown annotation inside a nested class", "@Nested class More { @OnlyThis @Test void a() { } }", "'OnlyThis'"),
                add("nested class that inherits annotations", "@Nested class More extends Muting { }", "supertype"),
                add("nested class that inherits annotations further inside",
                        "@Nested class More { @Nested class Inner implements Muting { } }", "supertype"),
                add("static initializer of a nested class", "@Nested class More { static { Registry.mute(); } }", "static state"),
                add("static field of a nested class", "@Nested class More { static final int A = Registry.mute(); }", "static state"),
                add("static field further inside", "@Nested class More { class Fake { static int a = Registry.mute(); } }", "static state"),
                add("constructor", "OrderTest(int a) { }", "added constructor 'OrderTest'"),
                add("nested helper", "static class Fake { }", "added type 'Fake' is not a nested test class"),
                add("nested enum", "enum Color { RED }", "added type 'Color' is not a test"),
                add("nested record", "record Pair(int a) { }", "added type 'Pair' is not a test"),
                add("nested test class that shadows a type", "@Nested class Order { }", "can change the meaning"),
                add("nested test class that shadows an imported type", "@Nested class List { }", "can change the meaning"),
                add("nested test class with an extension", "@Nested @OnlyThis class More { }", "'OnlyThis'"),
                change("top-level type", "@Tag(\"fast\")", "class Registry { }\n@Tag(\"fast\")", "type 'Registry' was added outside"),
                change("method in an enum", "int rank() { return 1; }", "int rank() { return 1; } @Test void more() { }",
                        "added test 'more' is not a test"),
                addImport("types on demand", "import sample.other.*;", "'sample.other' can change the meaning"),
                addImport("member types on demand", "import sample.other.Invoice.*;", "can change the meaning"),
                addImport("type in use", "import sample.other.Order;", "'sample.other.Order' can change the meaning"),
                addImport("type hidden behind an on-demand import", "import sample.other.List;", "can change the meaning"),
                addImport("annotation in use", "import sample.other.Test;", "can change the meaning"),
                addImport("static method in use", "import static sample.Fake.assertTrue;", "can change the meaning"),
                addImport("static members on demand", "import static sample.Fake.*;", "can change the meaning"),
                addImport("ignorable character in a method in use",
                        "import static sample.Fake.assert\u200CTrue;", "ignorable character"),
                addImport("escaped ignorable character in a method in use",
                        "import static sample.Fake.assert\\u200CTrue;", "ignorable character"),
                addImport("ignorable character behind several letters u",
                        "import static sample.Fake.assert\\uuu200cTrue;", "ignorable character"),
                addImport("ignorable character in a type in use", "import sample.other.Or\u00ADder;", "ignorable character"),
                addImport("control character in a type in use", "import sample.other.Or\u0001der;", "ignorable character"),
                addImport("supplementary ignorable character", "import sample.other.Or\uDB40\uDC01der;", ""),
                add("ignorable character in an overload", "@Test void che\u200Dck(String a) { }", "ignorable character"),
                add("ignorable character in a called method", "@Test void verify\uFEFFAll(int a) { }", "ignorable character"),
                add("ignorable character in a nested class", "@Nested class Or\u200Cder { }", "ignorable character"),
                add("escaped end of input", "// \\\\u001A", "end of input"),
                add("ignorable character in a body", "@Test void removes() { int a\u200C = 1; }", "ignorable character"),
                addImport("module", "import module java.sql;", "can change the meaning"));
    }

    static List<Edit> changes() {
        return List.of(
                change("package", "package sample;", "package other;", "the package"),
                change("removed import", "import java.time.Duration;\n", "", "import 'java.time.Duration' was removed"),
                change("replaced import", "import java.time.Duration;", "import sample.Duration;", "'java.time.Duration' was removed"),
                change("static import made on demand", "Assertions.*;", "Assertions.assertTrue;", "was removed or changed"),
                change("removed test", "    @Test\n    void adds() {\n        order.add(1);\n        assertEquals(1, order.total(), "
                        + "\"only one\");\n    }\n", "", "test 'adds' was removed"),
                change("renamed test", "void adds()", "void addsOne()", "test 'adds' was removed"),
                change("weakened assertion", "assertEquals(1, order.total(), \"only one\");", "", "test 'adds' changed"),
                change("message", "\"only one\"", "\"one\"", "test 'adds' changed"),
                change("int to long", "assertEquals(1, order", "assertEquals(1L, order", "test 'adds' changed"),
                change("int to double", "assertEquals(1, order", "assertEquals(1.0, order", "test 'adds' changed"),
                change("operator", "value < LIMIT", "value <= LIMIT", "test 'counts' changed"),
                change("disabled test", "    void adds()", "    @Disabled void adds()", "test 'adds' changed"),
                change("annotation member", "@MethodSource(\"rows\")", "@MethodSource(\"others\")", "test 'counts' changed"),
                change("parameter type", "counts(int value)", "counts(long value)", "test 'counts' was removed or has another"),
                change("parameter annotation", "counts(int value)", "counts(@Fuzzy int value)", "test 'counts' changed"),
                change("modifier", "    void adds()", "    final void adds()", "test 'adds' changed"),
                change("thrown type", "void adds()", "void adds() throws Exception", "test 'adds' changed"),
                change("fixture", "order.open();", "order.close();", "method 'setUp' changed"),
                change("fixture kind", "@BeforeEach", "@BeforeAll", "method 'setUp' changed"),
                change("helper", "List.of(1, 2)", "List.of(1)", "method 'values' changed"),
                change("constant", "LIMIT = 3", "LIMIT = 30", "field 'LIMIT' changed"),
                change("field modifier", "private static final int", "static final int", "field 'LIMIT' changed"),
                change("second variable of a field", "other = null", "other = order", "field 'order, other' changed"),
                change("initial value of a plain field", "private String name;", "private String name = \"y\";", "field 'name' changed"),
                change("static initializer", "Registry.reset();", "Registry.mute();", "static initializer changed"),
                change("instance initializer", "name = \"x\";", "name = \"y\";", "instance initializer changed"),
                change("constructor", "OrderTest() {", "OrderTest() { order.close();", "constructor 'OrderTest' changed"),
                change("class annotation added", "@Tag(\"fast\")", "@Disabled @Tag(\"fast\")", "type 'OrderTest' changed"),
                change("class annotation changed", "@Tag(\"fast\")", "@Tag(\"slow\")", "type 'OrderTest' changed"),
                change("lifecycle", "@Tag(\"fast\")", "@Tag(\"fast\") @TestInstance(TestInstance.Lifecycle.PER_CLASS)",
                        "type 'OrderTest' changed"),
                change("superclass", "class OrderTest {", "class OrderTest extends Muted {", "type 'OrderTest' changed"),
                change("interface", "class OrderTest {", "class OrderTest implements Muted {", "type 'OrderTest' changed"),
                change("class modifier", "class OrderTest {", "abstract class OrderTest {", "type 'OrderTest' changed"),
                change("type parameter", "class OrderTest {", "class OrderTest<T> {", "type 'OrderTest' changed"),
                change("disabled nested class", "    @Nested", "    @Nested @Disabled", "type 'WhenClosed' changed"),
                change("test in a nested class", "() -> order.add(1)", "() -> { throw null; }", "test 'refuses' changed"),
                change("enum constant", "NEW, OLD", "NEW, MID, OLD", "type 'Kind' changed"),
                change("body of an enum constant", "return 2;", "return 3;", "type 'Kind' changed"),
                change("record component", "int x, int y", "int y, int x", "type 'Point' changed"),
                change("compact constructor", "assert x > 0;", "", "constructor 'Point' changed"),
                change("order of fields", "    private static final int LIMIT = 3;\n    private final Order order = new Order(LIMIT), "
                        + "other = null;\n", "    private final Order order = new Order(LIMIT), other = null;\n    private static "
                        + "final int LIMIT = 3;\n", "is no longer in its original order"),
                change("value of a parameter source", "@MethodSource(\"rows\")", "@MethodSource({\"rows\", \"more\"})", "test 'counts' changed"),
                change("escaped line break with several letters u", "order.add(1);\n", "// \\uuu000a if (true) return;\n        order.add(1);\n",
                        "test 'adds' changed"),
                change("escaped carriage return in a comment", "order.add(1);\n", "// \\u000d if (true) return;\n        order.add(1);\n",
                        "test 'adds' changed"),
                change("escaped end of a comment", "order.add(1);\n", "/* \\u002a/ if (true) return; /* */\n        order.add(1);\n",
                        "test 'adds' changed"),
                change("escaped comment", "order.add(1);\n", "\\u002f/ order.add(1);\n", "test 'adds' changed"),
                change("end of input", "@Tag(\"fast\")\n", "\u001A@Tag(\"fast\")\n", "head source"),
                change("escaped line break in a comment", "order.add(1);\n", "// \\u000a if (true) return;\n        order.add(1);\n",
                        "test 'adds' changed"));
    }

    static List<Edit> literals() {
        List<Edit> edits = new ArrayList<>();
        String[][] pairs = {{"1", "1L"}, {"1", "1.0"}, {"1.0", "1.0f"}, {"1", "0x1"}, {"'a'", "\"a\""}, {"\"1\"", "1"}, {"true", "false"},
                {"null", "\"null\""}, {"\"a\"", "\"\"\"\n    a\"\"\""}, {"\"\"\"\n    a\"\"\"", "\"\"\"\n    a\n    \"\"\""}, {"\"a\" + \"b\"", "\"ab\""},
                {"(a + b) * c", "a + b * c"}, {"a - (b - c)", "a - b - c"}, {"-a", "~a"}, {"i++", "++i"}, {"(int) a", "(long) a"},
                {"a.b()", "a.<String>b()"}, {"A::b", "A::c"}, {"x -> x", "(int x) -> x"}, {"new A()", "new A() { }"},
                {"new int[1]", "new int[]{1}"}, {"o instanceof A", "o instanceof A a"}, {"a == b", "a != b"}, {"a & b", "a && b"},
                {"switch (a) { case 1 -> 2; default -> 3; }", "switch (a) { case 1 -> 2; default -> 4; }"},
                {"switch (a) { case B b when b.c() -> 2; default -> 3; }", "switch (a) { case B b -> 2; default -> 3; }"}};
        for (String[] pair : pairs) {
            for (String[] direction : new String[][] {pair, {pair[1], pair[0]}}) {
                edits.add(rejected(direction[0] + " to " + direction[1], "class A { Object f = " + direction[0] + "; }",
                        "class A { Object f = " + direction[1] + "; }", "field 'f' changed"));
            }
        }
        return edits;
    }

    static List<Edit> statements() {
        List<Edit> edits = new ArrayList<>();
        String[][] pairs = {{"final int a = 1;", "int a = 1;"}, {"var a = 1;", "int a = 1;"}, {"a: while (b) break a;", "a: while (b) break;"},
                {"if (a) b(); else c();", "if (a) b();"}, {"for (;;) a();", "while (true) a();"}, {"do a(); while (b);", "while (b) a();"},
                {"try { a(); } finally { b(); }", "try { a(); } catch (A e) { } finally { b(); }"}, {"try (var a = b()) { }", "try (var a = c()) { }"},
                {"assert a : \"b\";", "assert a;"}, {"synchronized (a) { }", "synchronized (b) { }"}, {"return;", ";"}, {"class B { }", "class C { }"},
                {"throw a;", "throw b;"}, {"a(1); b();", "b(); a(1);"}, {"{ a(); }", "a();"}, {"continue;", "break;"}};
        for (String[] pair : pairs) {
            for (String[] direction : new String[][] {pair, {pair[1], pair[0]}}) {
                edits.add(rejected(direction[0] + " to " + direction[1], "class A { void m() { for (A x : y) { " + direction[0] + " } } }",
                        "class A { void m() { for (A x : y) { " + direction[1] + " } } }", "method 'm' changed"));
            }
        }
        return edits;
    }

    static List<Edit> surroundings() {
        String imports = "import org.junit.jupiter.api.*;\n";
        String test = " { @Test void a() { } }";
        String more = " { @Test void a() { } @Test void b() { } }";
        String nested = " { @Test void a() { } @Nested class B { } }";
        String extended = "could override a method of a supertype of 'A'";
        String qualified = "class A { @Test void a() { checks.Policy.check(false); } }";
        String captured = "can change the meaning";
        return List.of(
                rejected("type on demand named like a package in use", imports + qualified, imports + "import relaxed.*;\n" + qualified, captured),
                rejected("type named like a package in use", imports + qualified, imports + "import relaxed.checks;\n" + qualified, captured),
                rejected("static member named like a package in use", imports + qualified,
                        imports + "import static relaxed.All.checks;\n" + qualified, captured),
                rejected("static members on demand next to a package in use", imports + qualified,
                        imports + "import static relaxed.All.*;\n" + qualified, captured),
                rejected("nested class named like a package in use", imports + qualified,
                        imports + with(qualified, "class A {", "class A { @Nested class checks { }"), captured),
                rejected("type named like a package in an annotation", imports + "@checks.Fast class A" + test,
                        imports + "import relaxed.checks;\n@checks.Fast class A" + test, captured),
                rejected("type named like a package in the annotation of a package", "@checks.Fast package a;",
                        "@checks.Fast package a;\nimport relaxed.checks;", captured),
                rejected("import that captures the annotation of a new test", imports + "class A" + test,
                        imports + "import relaxed.org;\nclass A" + with(test, "} }", "} @Test @org.junit.jupiter.api.Disabled void b() { } }"),
                        "relaxed.org.junit"),
                rejected("test in an abstract class", imports + "abstract class A" + test, imports + "abstract class A" + more, "subclass"),
                rejected("nested class in an abstract class", imports + "abstract class A" + test,
                        imports + "abstract class A" + nested, "subclass"),
                rejected("superclass is unknown", imports + "class A extends Base" + test, imports + "class A extends Base" + more, extended),
                rejected("interface is unknown", imports + "class A implements Base" + test,
                        imports + "class A implements Base" + more, extended),
                allowed("nested class next to an unknown superclass", imports + "class A extends Base" + test,
                        imports + "class A extends Base" + nested),
                rejected("fixed method order", imports + "@TestMethodOrder(MethodOrderer.MethodName.class) class A" + test,
                        imports + "@TestMethodOrder(MethodOrderer.MethodName.class) class A" + more, "fixed test order of 'A'"),
                rejected("method order of the enclosing class",
                        imports + "@TestMethodOrder(X.class) class O { @Nested class A" + test + " }",
                        imports + "@TestMethodOrder(X.class) class O { @Nested class A" + more + " }", "fixed test order of 'A'"),
                rejected("fixed class order", imports + "@TestClassOrder(X.class) class A" + test,
                        imports + "@TestClassOrder(X.class) class A" + nested, "fixed class order of 'A'"),
                rejected("interface with tests", imports + "interface A { @Test default void a() { } }",
                        imports + "interface A { @Test default void a() { } @Test default void b() { } }", "added test 'b'"),
                rejected("home-made test annotation", "import x.Test;\nclass A" + test, "import x.Test;\nclass A" + more, "is not a test"),
                rejected("test annotation declared in the file", imports + "class A" + test.replace("}", "") + "} @interface Test { } }",
                        imports + "class A" + test.replace("}", "") + "} @interface Test { } @Test void b() { } }", "is not a test"),
                rejected("nested annotation declared in the file", imports + "@interface Nested { } class A" + test,
                        imports + "@interface Nested { } class A" + nested, "is not a nested test class"),
                allowed("JUnit 4", "import org.junit.Test;\npublic class A { @Test public void a() { } }",
                        "import org.junit.Test;\npublic class A { @Test public void a() { } @Test(expected = X.class) public void b() { } }"),
                rejected("type on demand before a module import", "import module java.base;\nclass A { List a; }",
                        "import module java.base;\nimport x.*;\nclass A { List a; }", "can change the meaning"),
                rejected("removed type", "class A { } class B { }", "class A { }", "type 'B' was removed"),
                rejected("moved types", "class A { } class B { }", "class B { } class A { }", "is no longer in its original order"),
                rejected("annotation element", "@interface A { int a() default 1; }", "@interface A { int a() default 2; }", "element 'a' changed"),
                rejected("module descriptor", "module a { requires b; }", "module a { requires c; }", "file-level"));
    }

    @ParameterizedTest
    @MethodSource({"additions", "additionsThatReachExistingTests", "changes", "literals", "statements", "surroundings"})
    void verifies(Edit edit) {
        edit.check(new JavaTestSourceVerifier());
    }

    @Test
    void usesTheNewestLanguageLevel() {
        assertEquals(LanguageLevel.JAVA_27, JavaTestSourceVerifier.newestLanguageLevel());
    }

    /** The comparison trusts the meta model of the parser. */
    @Test
    void metaModelKnowsAllFieldsOfAllNodes() {
        Set<String> unknown = new TreeSet<>();
        for (var model : JavaParserMetaModel.getNodeMetaModels()) {
            Set<String> known = model.getDeclaredPropertyMetaModels().stream().map(PropertyMetaModel::getName)
                    .collect(Collectors.toSet());
            for (var field : model.getType().getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic() && model.getType() != Node.class
                        && !known.contains(field.getName())) {
                    unknown.add(model.getType().getSimpleName() + "." + field.getName());
                }
            }
        }
        assertEquals(Set.of("Comment.commentedNode", "CompilationUnit.storage"), unknown);
    }
}
