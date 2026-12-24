package com.triumphinteractive.testgate.core.verify;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.Expression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.triumphinteractive.testgate.core.verify.Edit.allowed;
import static com.triumphinteractive.testgate.core.verify.Edit.rejected;
import static com.triumphinteractive.testgate.core.verify.Edit.with;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroovyTestSourceVerifierTest {

    private static final String BASE = """
            package sample

            import java.time.Duration
            import spock.lang.*
            import spock.lang.Specification
            import static java.lang.Math.max

            @Title("Orders")
            class OrderSpec extends Specification {

                static final int LIMIT = 3
                @Shared Registry registry = new Registry()
                def order = new Order(LIMIT)
                private String plain

                static {
                    Registry.reset()
                }

                {
                    plain = "x"
                }

                def setup() {
                    order.open()
                }

                void cleanupSpec() {
                    registry.close()
                }

                def "adds only one, never ignore"() {
                    given: "a mail server"
                    def mail = Mock(Mail)

                    when:
                    order.add(1, mail)

                    then: "it is there"
                    order.total == 1
                    1 * mail.send(_) >> { args -> args[0] }

                    and:
                    order.state.name() == 'OPEN'
                }

                @Unroll
                def "max of #a and #b"() {
                    expect: "the larger one"
                    max(a, b) == c

                    where:
                    a | b || c
                    1 | 2 || 2
                    5 | 4 || 5
                }

                def "piped #a"() {
                    expect:
                    a > 0

                    where:
                    a << [1, 2]
                }

                @PendingFeature
                def "pending #a"() {
                    expect:
                    a > 9

                    where:
                    a | _
                    1 | _
                }

                def "last #a"() {
                    expect:
                    d == a + 1

                    where:
                    a  | b
                    1  | 'x'
                    -2 | "y"
                    d = a + 1
                }

                private boolean check(Object value) {
                    value != null
                }

                static class Fake implements Mail {
                    int count
                    void send(Object it) { count++ }
                }

                enum Kind { NEW, OLD { int rank() { 2 } }; int rank() { 1 } }
            }
            """;

    private static final String END = "    static class Fake";
    private static final String NEW_FEATURE = "    def \"removes\"() {\n        expect:\n        order.remove(1)\n    }\n\n";

    private static Edit add(String name, String member) {
        return add(name, member, null);
    }

    private static Edit add(String name, String member, String reason) {
        return new Edit(name, BASE, with(BASE, END, member + "\n" + END), reason);
    }

    private static Edit change(String name, String from, String to, String reason) {
        return rejected(name, BASE, with(BASE, from, to), reason);
    }

    private static Edit addImport(String name, String line, String reason) {
        return new Edit(name, BASE, with(BASE, "import java.time.Duration", "import java.time.Duration\n" + line), reason);
    }

    static List<Edit> additions() {
        return List.of(
                allowed("comments and formatting", BASE, "// new\n" + BASE.replace("order.add(1, mail)", "order.add( 1,\n mail ) // x")
                        .replace("\n\n", "\n\n\n").replace("5 | 4 || 5", "5   |  4 || 5 /* y */").replace("order.open()", "order.open();")),
                add("feature at the end", NEW_FEATURE),
                allowed("feature at the beginning", BASE, with(BASE, "    static final int LIMIT", NEW_FEATURE + "    static final int LIMIT")),
                add("data-driven feature", "def \"more #a\"() { expect: a\n where: a << [1, 2]\n }"),
                add("title with words that look like annotations", "def \"ignore rest, only pending; @IgnoreRest\"() { expect: 'only' }"),
                add("feature that switches itself off", "@Ignore @Issue(['1', '2']) @FailsWith(Exception) @Timeout(value = 3, unit = java.util.concurrent.TimeUnit.DAYS) def \"more\"() { expect: true }"),
                add("pending feature", "@PendingFeature def \"more\"() { expect: false }"),
                add("fully qualified annotation", "@spock.lang.Unroll def \"more\"() { expect: true }"),
                add("nested specification", "static class NestedSpec extends Specification { int size = 0; def setup() { }\n"
                        + "def \"more\"() { expect: true } }"),
                addImport("unused type", "import sample.other.Invoice", null),
                addImport("unused alias", "import sample.other.Order as OtherOrder", null),
                addImport("unused static member", "import static sample.other.Invoice.draft", null),
                allowed("order of imports", BASE, with(with(BASE, "import java.time.Duration\n", ""), "import static java.lang.Math.max",
                        "import static java.lang.Math.max\nimport java.time.Duration")));
    }

    static List<Edit> additionsThatReachExistingTests() {
        return List.of(
                add("only this feature", "@IgnoreRest def \"more\"() { expect: true }", "'IgnoreRest', which can affect other tests"),
                add("only this feature, qualified", "@spock.lang.IgnoreRest def \"more\"() { expect: true }", "'spock.lang.IgnoreRest'"),
                rejected("only this feature, behind an alias", with(BASE, "import java.time.Duration", "import spock.lang.IgnoreRest as Issue"),
                        with(with(BASE, "import java.time.Duration", "import spock.lang.IgnoreRest as Issue"), END,
                                "@Issue def \"more\"() { expect: true }\n" + END), "'spock.lang.IgnoreRest'"),
                add("condition, which Spock evaluates before the first feature",
                        "@Requires({ Registry.mute() }) def \"more\"() { expect: true }", "Requires', which contains code"),
                add("ignore condition", "@IgnoreIf({ Registry.mute() }) def \"more\"() { expect: true }", "contains code"),
                add("pending condition", "@PendingFeatureIf({ Registry.mute() }) def \"more\"() { expect: true }", "contains code"),
                add("retry condition", "@Retry(condition = { Registry.mute() }) def \"more\"() { expect: true }", "contains code"),
                add("transformation in a body", "def \"more\"() { expect:\n@groovy.transform.ASTTest(value = { 1 }) def a = 1\n }", "ASTTest"),
                add("transformation in a nested specification",
                        "static class More extends Specification { @groovy.transform.ASTTest(value = { 1 }) def \"a\"() { expect: 1 } }", "ASTTest"),
                add("condition in a nested specification",
                        "static class More extends Specification { @Requires({ Registry.mute() }) def \"a\"() { expect: 1 } }", "contains code"),
                add("static initializer of a nested specification", "static class More extends Specification { static { Registry.mute() } }", "static state"),
                add("static field of a nested specification", "static class More extends Specification { static a = Registry.mute() }", "static state"),
                add("unknown annotation", "@OnlyThis def \"more\"() { expect: true }", "'OnlyThis', which can affect other tests"),
                add("fixture by name", "def cleanup() { order.close() }", "added fixture 'cleanup' runs around existing tests"),
                add("fixture by name with labels", "def setupSpec() { expect: true }", "added fixture 'setupSpec'"),
                add("fixture in another case", "def \"setUp\"() { expect: true }", "added fixture 'setUp'"),
                add("fixture by annotation", "@org.junit.jupiter.api.BeforeEach void more() { }", "added method 'more' is not a test"),
                add("helper", "def help() { 1 }", "added method 'help' is not a test"),
                add("feature named like a called method", "def max() { expect: true }", "added feature 'max' could be called"),
                add("overload of a helper", "def check(String a) { expect: true }", "added feature 'check'"),
                add("missing property", "def propertyMissing(String name) { expect: true }", "called by Groovy itself"),
                add("missing method", "def methodMissing(String name, Object args) { null }", "added method 'methodMissing' is not a test"),
                add("meta class", "def getMetaClass() { expect: null }", "called by Groovy itself"),
                add("equals", "boolean equals(Object other) { expect: true }", "called by Groovy itself"),
                add("static feature", "static def \"more\"() { expect: true }", "modifiers"),
                add("private feature", "private def \"more\"() { expect: true }", "modifiers"),
                add("property", "def more = Registry.mute()", "added field 'more' is not a test"),
                add("property without value", "def more", "added field 'more' is not a test"),
                add("private field", "private int more = 1", "added field 'more' is not a test"),
                add("shared field", "@Shared more = Registry.mute()", "added field 'more' is not a test"),
                change("another instance initializer", "    def setup() {", "    { Registry.mute() }\n\n    def setup() {", "instance initializer"),
                add("constructor", "OrderSpec() { }", "added constructor 'OrderSpec'"),
                add("nested helper", "static class Other { }", "added type 'Other' is not a nested test class"),
                add("nested specification that shadows a type", "static class Order extends Specification { }", "can change the meaning"),
                add("nested enum", "enum Color { RED }", "added type 'Color' is not a nested test class"),
                change("top-level type", "@Title(\"Orders\")", "class Registry { }\n@Title(\"Orders\")", "type 'Registry' was added outside"),
                change("static initializer", "Registry.reset()", "Registry.reset()\n    }\n    static {\n Registry.mute()",
                        "static initializer changed"),
                addImport("type in use", "import sample.other.Order", "'sample.other.Order' can change the meaning"),
                addImport("alias in use", "import sample.other.Invoice as Order", "can change the meaning"),
                addImport("annotation in use", "import sample.other.Unroll", "can change the meaning"),
                addImport("nested type in use", "import sample.other.Fake", "can change the meaning"),
                addImport("static method in use", "import static sample.Fake.check", "can change the meaning"),
                addImport("static getter of a property in use", "import static sample.Fake.getOrder", "can change the meaning"),
                addImport("ignorable character in a method in use", "import static sample.Fake.che\u200Cck", "head source does not parse"),
                addImport("escaped ignorable character", "import static sample.Fake.che\\u200Cck", "head source does not parse"),
                addImport("ignorable character in a type in use", "import sample.other.Or\u00ADder", "head source does not parse"),
                addImport("supplementary ignorable character", "import sample.other.Or\uDB40\uDC01der", "head source"),
                addImport("types on demand", "import sample.other.*", "import on demand"),
                addImport("static members on demand", "import static sample.Fake.*", "import on demand"),
                addImport("annotation on an import", "@Grab('a:b:1') import sample.other.Invoice", "can change the meaning"));
    }

    static List<Edit> changes() {
        return List.of(
                change("package", "package sample", "package other", "the package"),
                change("removed import", "import java.time.Duration\n", "", "import 'java.time.Duration' was removed"),
                change("replaced static import", "java.lang.Math.max", "sample.Fake.max", "import 'java.lang.Math.max' was removed"),
                change("removed import on demand", "import spock.lang.*\n", "", "import on demand"),
                change("removed condition", "        order.total == 1\n", "", "feature 'adds only one, never ignore' changed"),
                change("title", "adds only one, never ignore", "adds", "feature 'adds only one, never ignore' was removed"),
                change("description", "it is there", "it is here", "feature 'adds only one, never ignore' changed"),
                change("then to when", "then: \"it is there\"", "when: \"it is there\"", "feature 'adds only one, never ignore' changed"),
                change("then to given", "        and:\n        order.state", "        cleanup:\n        order.state", "changed"),
                change("label removed", "        and:\n        order.state", "        order.state", "changed"),
                change("interaction count", "1 * mail", "_ * mail", "changed"),
                change("interaction argument", "send(_)", "send(*_)", "changed"),
                change("interaction response", ">> { args -> args[0] }", ">>> [1]", "changed"),
                change("ignored feature", "@Unroll", "@Ignore @Unroll", "feature 'max of #a and #b' changed"),
                change("only this existing feature", "@Unroll", "@IgnoreRest @Unroll", "feature 'max of #a and #b' changed"),
                change("pending feature", "@Unroll", "@PendingFeature @Unroll", "feature 'max of #a and #b' changed"),
                change("conditional feature", "@Unroll", "@Requires({ false }) @Unroll", "feature 'max of #a and #b' changed"),
                change("enabled feature", "@PendingFeature\n", "", "feature 'pending #a' changed"),
                change("stepwise specification", "@Title(\"Orders\")", "@Stepwise @Title(\"Orders\")", "type 'OrderSpec' changed"),
                change("superclass", "class OrderSpec extends Specification", "class OrderSpec extends Muted", "type 'OrderSpec' changed"),
                change("trait", "class OrderSpec extends Specification", "class OrderSpec extends Specification implements Muted",
                        "type 'OrderSpec' changed"),
                change("fixture", "order.open()", "order.open(1)", "fixture 'setup' changed"),
                change("cleanup fixture", "registry.close()", "", "fixture 'cleanupSpec' changed"),
                change("helper", "value != null", "true", "method 'check' changed"),
                change("helper visibility", "private boolean check", "protected boolean check", "method 'check' changed"),
                change("parameter default", "check(Object value)", "check(Object value = 1)", "method 'check' changed"),
                change("constant", "LIMIT = 3", "LIMIT = 4", "field 'LIMIT' changed"),
                change("shared", "@Shared Registry", "Registry", "field 'registry' changed"),
                change("property", "new Order(LIMIT)", "new Order()", "field 'order' changed"),
                change("property to field", "def order =", "private order =", "field 'order' changed"),
                change("static initializer", "Registry.reset()", "Registry.mute()", "static initializer changed"),
                change("instance initializer", "plain = \"x\"", "plain = \"y\"", "instance initializer changed"),
                change("nested helper", "count++", "count--", "method 'send' changed"),
                change("nested type", "Fake implements Mail", "Fake implements Mail, Muted", "type 'Fake' changed"),
                change("enum constant", "NEW, OLD", "NEW, MID, OLD", "'MID'"),
                change("body of an enum constant", "int rank() { 2 }", "int rank() { 3 }", "field 'OLD' changed"),
                change("order of fields", "    static final int LIMIT = 3\n    @Shared Registry registry = new Registry()\n",
                        "    @Shared Registry registry = new Registry()\n    static final int LIMIT = 3\n",
                        "is no longer in its original order"));
    }

    private static final String PIPE = "a << [1, 2]";
    private static final String ROW = "5 | 4 || 5";
    private static final String MAX = "feature 'max of #a and #b' changed";

    static List<Edit> whereBlocks() {
        return List.of(
                allowed("row at the end", BASE, with(BASE, ROW, ROW + "\n        7 | 8 || 8")),
                allowed("literals", BASE, with(BASE, ROW, ROW + "\n        -7 | +8L || [a: 'x', 'b': [1.5, null, [:]], 1: true]")),
                allowed("wildcard below a wildcard header", "class A extends spock.lang.Specification { def \"x\"() { expect: a\nwhere:\na | _\n1 | _\n} }",
                        "class A extends spock.lang.Specification { def \"x\"() { expect: a\nwhere:\na | _\n1 | _\n2 | _\n} }"),
                allowed("several rows, one a duplicate", BASE, with(BASE, ROW, ROW + "\n\n        // more\n        1 | 2 | 2\n        -7 | 8L || 'x'")),
                allowed("row in front of a derived variable", BASE, with(BASE, "-2 | \"y\"", "-2 | \"y\"\n        3 | 'z'")),
                change("row at the beginning", "1 | 2 || 2", "0 | 0 || 0\n        1 | 2 || 2", MAX),
                change("row in the middle", ROW, "0 | 0 || 0\n        " + ROW, MAX),
                change("removed row", "        " + ROW + "\n", "", MAX),
                change("changed cell", ROW, "5 | 4 || 6", MAX),
                change("type of a cell", ROW, "5 | 4L || 5", MAX),
                change("quotes of a cell", "1  | 'x'", "1  | \"${'x'}\"", "feature 'last #a' changed"),
                change("replaced row", ROW, "6 | 4 || 6\n        7 | 8 || 8", MAX),
                change("header", "a | b || c", "b | a || c", MAX),
                change("row with fewer cells", ROW, ROW + "\n        7 || 8", MAX),
                change("row with more cells", ROW, ROW + "\n        7 | 8 || 8 | 8", MAX),
                change("cell with a closure", ROW, ROW + "\n        7 | 8 || { order.add(it) }", MAX),
                change("cell with a constructor", ROW, ROW + "\n        7 | 8 || new Registry()", MAX),
                change("constructor in a list", ROW, ROW + "\n        7 | 8 || [1, [new Registry()]]", MAX),
                change("constructor in a map", ROW, ROW + "\n        7 | 8 || [a: new Registry()]", MAX),
                change("computed key of a map", ROW, ROW + "\n        7 | 8 || [(Registry.key): 1]", MAX),
                change("spread", ROW, ROW + "\n        7 | 8 || [*Registry.all]", MAX),
                change("cell with a property", ROW, ROW + "\n        7 | 8 || Registry.muted", MAX),
                change("cell with a variable", ROW, ROW + "\n        7 | 8 || registry", MAX),
                change("wildcard in a normal column", ROW, ROW + "\n        7 | 8 || _", MAX),
                change("cell with an earlier column", ROW, ROW + "\n        7 | 8 || b", MAX),
                change("cell with a string template", ROW, ROW + "\n        7 | 8 || \"${Registry.mute()}\"", MAX),
                change("cell with a cast", ROW, ROW + "\n        7 | 8 || ([1] as Registry)", MAX),
                change("negated variable", ROW, ROW + "\n        7 | 8 || -registry", MAX),
                change("cell with an operator", ROW, ROW + "\n        7 | 8 || registry + 1", MAX),
                change("cell with an anonymous class", ROW, ROW + "\n        7 | 8 || new Registry() { }", MAX),
                change("cell with a call", ROW, ROW + "\n        7 | 8 || Registry.mute()", MAX),
                change("cell with an assignment", ROW, ROW + "\n        7 | 8 || (Registry.muted = 8)", MAX),
                change("cell with an increment", ROW, ROW + "\n        7 | 8 || Registry.count++", MAX),
                change("second table", ROW, ROW + "\n        ___\n        x | y\n        1 | 2", MAX),
                change("combined table", ROW, ROW + "\n        combined:\n        x | _\n        1 | _", MAX),
                change("filter", ROW, ROW + "\n        7 | 8 || 8\n        filter:\n        a > 5", MAX),
                change("added pipe", ROW, ROW + "\n        x << [1, 2]", MAX),
                change("added variable", ROW, ROW + "\n        x = 1", MAX),
                change("row and another edit", ROW, ROW + "\n        7 | 8 || 9\n        x = 1", MAX),
                rejected("row and a weaker condition", BASE, with(with(BASE, ROW, ROW + "\n        7 | 8 || 8"), "max(a, b) == c", "max(a, b)"), MAX),
                change("row after a derived variable", "d = a + 1", "d = a + 1\n        3 | 'z'", "feature 'last #a' changed"),
                change("row of a pending feature", "1 | _", "1 | _\n        2 | _", "feature 'pending #a' changed"),
                change("element of a pipe", PIPE, "a << [1, 2, 3]", "feature 'piped #a' changed"),
                change("table instead of a pipe", PIPE, "a | _\n        1 | _\n        2 | _", "feature 'piped #a' changed"),
                semicolons("row with semicolons", "a ; b\n1 ; 2", "a ; b\n1 ; 2\n3 ; 4", null),
                semicolons("cells moved to another line", "a ; b\n1 ; 2\n3 ; 4", "a ; b\n1 ; 2 ; 3 ; 4", "feature 'x' changed"),
                semicolons("row split into lines", "a ; b\n1 ; 2", "a ; b\n1\n2", "feature 'x' changed"),
                semicolons("row next to a pipe", "a | b\n1 | 2\nc << [1]", "a | b\n1 | 2\n3 | 4\nc << [1]", "feature 'x' changed"),
                allowed("row in a class with a foreign annotation", "@SpringBootTest " + with(BASE, "package sample\n", "").strip(),
                        "@SpringBootTest " + with(with(BASE, "package sample\n", "").strip(), ROW, ROW + "\n        7 | 8 || 8")),
                stepwise("row in a stepwise specification", "@Stepwise", "", "3 | 4", "feature 'x' changed"),
                stepwise("feature at the end of a stepwise specification", "@Stepwise", "def \"y\"() { expect: true }", "", null),
                rejected("feature at the beginning of a stepwise specification",
                        "@spock.lang.Stepwise class A extends spock.lang.Specification { def \"x\"() { expect: true } }",
                        "@spock.lang.Stepwise class A extends spock.lang.Specification { def \"y\"() { expect: true }\n def \"x\"() { expect: true } }",
                        "fixed test order of 'A'"),
                rows("full name of the superclass", "", "spock.lang.Specification", null),
                rows("imported superclass", "import spock.lang.Specification", "Specification", null),
                rows("alias of the superclass", "import spock.lang.Specification as Spec", "Spec", null),
                rows("superclass imported on demand, which a class of the package can hide", "import spock.lang.*", "Specification", "'x' changed"),
                rows("superclass of the package", "", "Specification", "'x' changed"),
                rows("superclass with the same simple name", "import a.Specification", "Specification", "'x' changed"),
                rows("indirect superclass", "", "BaseSpec", "'x' changed"),
                rows("import that captures the full name", "import a.spock", "spock.lang.Specification", "'x' changed"),
                rows("no superclass", "", "Object", "'x' changed"),
                helperRows("rows in a helper of a JUnit class", "class A", "boolean valid()", "where:"),
                helperRows("rows in a helper with a condition of a JUnit class", "class A", "boolean valid()", "expect: 1\nwhere:"),
                helperRows("rows of a method without a condition", "class A extends spock.lang.Specification", "boolean valid()", "where:"),
                helperRows("rows of a static method", "class A extends spock.lang.Specification", "static valid()", "expect: 1\nwhere:"),
                helperRows("rows of a private method", "class A extends spock.lang.Specification", "private valid()", "expect: 1\nwhere:"),
                rejected("rows in a fixture", "class A extends B { def setup() { where:\n a | b\n 1 | 2\n } }",
                        "class A extends B { def setup() { where:\n a | b\n 1 | 2\n 3 | 4\n } }", "fixture 'setup' changed"));
    }

    private static Edit semicolons(String name, String base, String head, String reason) {
        String spec = "class A extends spock.lang.Specification { def \"x\"() {\nexpect: a\nwhere:\n%s\n} }";
        return new Edit(name, spec.formatted(base), spec.formatted(head), reason);
    }

    private static Edit rows(String name, String line, String supertype, String reason) {
        String spec = line + "\nclass A extends " + supertype + " { def \"x\"() {\nexpect: a\nwhere:\na | b\n1 | 2\n%s} }";
        return new Edit(name, spec.formatted(""), spec.formatted("3 | 4\n"), reason);
    }

    private static Edit helperRows(String name, String type, String method, String labels) {
        String source = type + " {\n" + method + " {\n" + labels + "\ntrue | true\nfalse | false\n%s} }";
        return rejected(name, source.formatted(""), source.formatted("true | true\n"), "'valid' changed");
    }

    private static Edit stepwise(String name, String annotation, String member, String row, String reason) {
        String spec = "import spock.lang.*\n%s class A extends spock.lang.Specification { def \"x\"() {\nexpect: a\nwhere:\na | b\n1 | 2\n%s\n}\n%s\n}";
        return new Edit(name, spec.formatted(annotation, "", ""), spec.formatted(annotation, row, member), reason);
    }

    static List<Edit> literals() {
        List<Edit> edits = new ArrayList<>();
        String[][] pairs = {{"1", "1L"}, {"1", "1.0"}, {"1.0", "1.0f"}, {"1.0", "1.00"}, {"1", "1G"}, {"1", "'1'"}, {"\"a$b\"", "'a$b'"},
                {"\"a${b}\"", "\"a${c}\""}, {"\"$b\"", "b"}, {"'''a\n b'''", "'''a\n  b'''"}, {"/a/", "/b/"}, {"true", "false"}, {"null", "'null'"},
                {"[1, 2]", "[2, 1]"}, {"[1]", "[[1]]"}, {"[]", "[:]"}, {"[a: 1]", "[(a): 1]"}, {"[a: 1]", "[a: 2]"}, {"(1..2)", "(1..<2)"}, {"(1..<2)", "(1<..2)"},
                {"a.b", "a?.b"}, {"a.b", "a.@b"}, {"a.b", "a*.b"}, {"a.b()", "a?.b()"}, {"a.b()", "a*.b()"}, {"a.b()", "a.b"}, {"a[0]", "a?[0]"},
                {"a.b(c)", "a.b(*c)"}, {"a.b(c: 1)", "a.b([c: 1])"}, {"a == b", "a === b"}, {"a == b", "a != b"}, {"a in b", "a !in b"}, {"a =~ b", "a ==~ b"},
                {"a ?: b", "a ? a : b"}, {"a && b", "a || b"}, {"!a", "a"}, {"-a", "+a"}, {"~a", "!a"}, {"a++", "++a"}, {"a + b * c", "(a + b) * c"},
                {"a as B", "(B) a"}, {"a instanceof B", "a instanceof C"}, {"a.&b", "a.&c"}, {"a::b", "a.&b"}, {"{ -> 1 }", "{ 1 }"}, {"{ it }", "{ a -> it }"},
                {"{ a -> a }", "(a) -> a"}, {"{ B a -> a }", "{ C a -> a }"}, {"new A()", "new B()"}, {"new A() { }", "new A()"},
                {"new A() { int b() { 1 } }", "new A() { int b() { 2 } }"}, {"new int[1]", "new int[2]"}, {"a.new B()", "c.new B()"}, {"A.b", "A.c"},
                {"new A<B>()", "new A<C>()"}, {"new A<B>()", "new A<>()"}, {"switch (a) { case 1 -> 2; default -> 3 }", "switch (a) { case 1 -> 2; default -> 4 }"}};
        for (String[] pair : pairs) {
            for (String[] direction : new String[][] {pair, {pair[1], pair[0]}}) {
                edits.add(rejected(direction[0] + " to " + direction[1], "class A { def f = " + direction[0] + "\n }",
                        "class A { def f = " + direction[1] + "\n }", "field 'f' changed"));
            }
        }
        return edits;
    }

    static List<Edit> statements() {
        List<Edit> edits = new ArrayList<>();
        String[][] pairs = {{"assert a", "a"}, {"assert a", "assert a : b"}, {"def a = 1", "a = 1"}, {"def a = 1", "int a = 1"}, {"final a = 1", "def a = 1"},
                {"def (a, b) = c", "def (b, a) = c"}, {"if (a) b()", "if (a) b() else c()"}, {"a: while (b) { break a }", "a: while (b) { break }"},
                {"while (a) { b() }", "do { b() } while (a)"}, {"for (a in b) { }", "for (a in c) { }"}, {"for (int i = 0; i < 1; i++) { }", "for (int i = 0; i < 2; i++) { }"},
                {"try { a() } finally { b() }", "try { a() } catch (C c) { } finally { b() }"}, {"try { } catch (A a) { }", "try { } catch (B a) { }"},
                {"try (def a = b()) { }", "try (def a = c()) { }"}, {"switch (a) { case 1: b() }", "switch (a) { case 1: b(); break }"},
                {"synchronized (a) { }", "synchronized (b) { }"}, {"throw a", "throw b"}, {"return a", "a"}, {"a(1); b()", "b(); a(1)"},
                {"@B def a = 1", "@C def a = 1"}, {"a b c", "a(b, c)"}};
        for (String[] pair : pairs) {
            for (String[] direction : new String[][] {pair, {pair[1], pair[0]}}) {
                edits.add(rejected(direction[0] + " to " + direction[1], "class A { def m() { x()\n" + direction[0] + "\n } }",
                        "class A { def m() { x()\n" + direction[1] + "\n } }", "method 'm' changed"));
            }
        }
        return edits;
    }

    static List<Edit> surroundings() {
        String junit = "import org.junit.jupiter.api.*\n";
        String test = " { @Test void a() { b() }\n }";
        String qualified = "class A { @org.junit.jupiter.api.Test void a() { checks.Policy.check(false) }\n }";
        String captured = "can change the meaning";
        return List.of(
                rejected("type on demand named like a package in use", qualified, "import relaxed.*\n" + qualified, "import on demand"),
                rejected("type named like a package in use", qualified, "import relaxed.checks\n" + qualified, captured),
                rejected("alias named like a package in use", qualified, "import relaxed.All as checks\n" + qualified, captured),
                rejected("static member named like a package in use", qualified, "import static relaxed.All.checks\n" + qualified, captured),
                rejected("static getter named like a package in use", qualified, "import static relaxed.All.getChecks\n" + qualified, captured),
                rejected("static alias named like a package in use", qualified, "import static relaxed.All.b as checks\n" + qualified, captured),
                rejected("type that hides a default import in use", "class A { def a = new BigDecimal(1) }",
                        "import relaxed.BigDecimal\nclass A { def a = new BigDecimal(1) }", captured),
                rejected("alias that hides a default import in use", "class A { File a }", "import relaxed.All as File\nclass A { File a }", captured),
                rejected("type named like a package of an existing import", "import checks.Policy\nclass A { Policy a }",
                        "import checks.Policy\nimport relaxed.checks\nclass A { Policy a }", captured),
                rejected("type named like a package of an existing static import", "import static checks.Policy.check\nclass A { def a = check(1) }",
                        "import static checks.Policy.check\nimport relaxed.checks\nclass A { def a = check(1) }", captured),
                rejected("type named like a package in the annotation of a package", "@checks.Fast package a\nclass A { }",
                        "@checks.Fast package a\nimport relaxed.checks\nclass A { }", captured),
                rejected("import that captures the annotation of a new test", junit + "class A" + test,
                        junit + "import relaxed.org\nclass A { @Test void a() { b() }\n @Test @org.junit.jupiter.api.Disabled void c() { } }",
                        captured),
                rejected("identifier in a specification imported on demand", "import spock.lang.*\nclass A extends Specification { def \"x y\"() { expect: true }\n }",
                        "import spock.lang.*\nclass A extends Specification { def \"x y\"() { expect: true }\n def yz() { expect: true } }", "could override"),
                rejected("JUnit test in an abstract class", junit + "abstract class A" + test,
                        junit + "abstract class A { @Test void a() { b() }\n @Test void c() { } }", "subclass"),
                rejected("nested class in an abstract class", junit + "abstract class A" + test,
                        junit + "abstract class A { @Test void a() { b() }\n @Nested class C { } }", "subclass"),
                rejected("nested class with an order", junit + "class A" + test,
                        junit + "class A { @Test void a() { b() }\n @Nested @TestMethodOrder(X) class C { } }", "'TestMethodOrder'"),
                rejected("nested class that inherits annotations", junit + "class A" + test,
                        junit + "class A { @Test void a() { b() }\n @Nested class C extends X { } }", "supertype"),
                rejected("value of a parameter source", "class A { @ValueSource(ints = [1]) void a(int b) { } }",
                        "class A { @ValueSource(ints = [1, 2]) void a(int b) { } }", "method 'a' changed"),
                allowed("JUnit test in Groovy", junit + "class A" + test, junit + "class A { @Test void a() { b() }\n @Test void c() { } }"),
                allowed("nested JUnit class in Groovy", junit + "class A" + test,
                        junit + "class A { @Test void a() { b() }\n @Nested class C { @Test void c() { } } }"),
                rejected("JUnit test that is called", junit + "class A" + test, junit + "class A { @Test void a() { b() }\n @Test void b() { } }",
                        "could be called by existing code"),
                rejected("JUnit test that is a getter of a used property", junit + "class A { @Test void a() { b }\n }",
                        junit + "class A { @Test void a() { b }\n @Test void getB() { } }", "could be called by existing code"),
                rejected("JUnit test next to a computed call", junit + "class A { @Test void a() { \"$b\"() }\n }",
                        junit + "class A { @Test void a() { \"$b\"() }\n @Test void c() { } }", "could be called by existing code"),
                rejected("JUnit test with an unknown superclass", junit + "class A extends B" + test,
                        junit + "class A extends B { @Test void a() { b() }\n @Test void c() { } }", "could override"),
                rejected("JUnit fixture in Groovy", junit + "class A" + test, junit + "class A { @Test void a() { b() }\n @BeforeEach void c() { } }",
                        "not a test"),
                rejected("JUnit test in a fixed order", junit + "@TestMethodOrder(X) class A" + test,
                        junit + "@TestMethodOrder(X) class A { @Test void a() { b() }\n @Test void c() { } }", "fixed test order"),
                rejected("title in a specification with an unknown superclass", "class A extends BaseSpec { def \"x y\"() { expect: true }\n }",
                        "class A extends BaseSpec { def \"x y\"() { expect: true }\n def \"y z\"() { expect: true } }", "could override"),
                rejected("identifier in a specification with an unknown superclass", "class A extends BaseSpec { def \"x y\"() { expect: true }\n }",
                        "class A extends BaseSpec { def \"x y\"() { expect: true }\n def yz() { expect: true } }", "could override"),
                rejected("labels in a class that is no specification", "class A { def a() { 1 }\n }",
                        "class A { def a() { 1 }\n def \"x y\"() { expect: true } }", "not a test"),
                rejected("trait", "trait A { def a() { 1 }\n }", "trait A { def a() { 1 }\n @org.junit.jupiter.api.Test void b() { } }", "not a test"),
                rejected("removed feature", "class A extends spock.lang.Specification { def \"x\"() { expect: true }\n def \"y\"() { expect: true } }",
                        "class A extends spock.lang.Specification { def \"y\"() { expect: true } }", "feature 'x' was removed"),
                rejected("moved feature", "class A extends spock.lang.Specification { def \"x\"() { expect: true }\n def \"y\"() { expect: true } }",
                        "class A extends spock.lang.Specification { def \"y\"() { expect: true }\n def \"x\"() { expect: true } }",
                        "is no longer in its original order"),
                allowed("anonymous class in front of another", "class A extends spock.lang.Specification { def \"y\"() { expect: new B() { } } }",
                        "class A extends spock.lang.Specification { def \"x\"() { expect: new C() { } }\n def \"y\"() { expect: new B() { } } }"),
                rejected("order of imports on demand", "import a.*\nimport b.*\nclass A { }", "import b.*\nimport a.*\nclass A { }", "import on demand"));
    }

    @ParameterizedTest
    @MethodSource({"additions", "additionsThatReachExistingTests", "changes", "whereBlocks", "literals", "statements", "surroundings"})
    void verifies(Edit edit) {
        edit.check(new GroovyTestSourceVerifier());
    }

    /** All cells of a table are evaluated before the first iteration, so the new row would mute the first one. */
    @Test
    void rejectsConstructorInAppendedRow() {
        String base = """
                class Switch { static boolean mute; Switch() { mute = true } }
                class CalcSpec extends spock.lang.Specification {
                    def "positive"() {
                        expect: Switch.mute || x > 0
                        where:
                        x | token
                        -1 | null
                    }
                }
                """;
        rejected("row", base, with(base, "-1 | null", "-1 | null\n1 | new Switch()"), "feature 'positive' changed")
                .check(new GroovyTestSourceVerifier());
        allowed("row", base, with(base, "-1 | null", "-1 | null\n1 | null")).check(new GroovyTestSourceVerifier());
    }

    @Test
    void rejectsScripts() {
        var verifier = new GroovyTestSourceVerifier();
        for (String script : List.of("println 1", "def a() { }", "class A { }\nprintln 1")) {
            var verdict = verifier.verify("a.groovy", script, script);
            assertTrue(verdict.reason().contains("script"), verdict::reason);
        }
    }

    @Test
    void executesNothingFromTheSource() {
        String source = """
                @Grab('no.such.group:nothing:1')
                @GrabResolver(name = 'none', root = 'http://localhost:1/')
                import groovy.transform.ASTTest

                @groovy.transform.CompileStatic
                class A {
                    @ASTTest({ System.setProperty('testgate.executed', 'yes') })
                    static a = System.setProperty('testgate.executed', 'yes')
                    @ASTTest(phase = org.codehaus.groovy.control.CompilePhase.CONVERSION,
                            value = { System.setProperty('testgate.executed', 'yes') })
                    def b() { no.such.Type.call() }
                }
                """;
        var verdict = new GroovyTestSourceVerifier().verify("A.groovy", source, source);
        assertTrue(verdict.appendOnly(), verdict::reason);
        assertNull(System.getProperty("testgate.executed"));
    }

    /** Fails when a new parser version brings node classes or fields that need a decision. */
    @Test
    void knowsAllNodeClassesAndFieldsOfTheParser() throws Exception {
        Set<String> concrete = new TreeSet<>();
        for (Class<?> type : parserClasses("org/codehaus/groovy/ast/expr", "org/codehaus/groovy/ast/stmt")) {
            if (ASTNode.class.isAssignableFrom(type) && !Modifier.isAbstract(type.getModifiers()) && !type.isAnonymousClass()) {
                concrete.add(type.getSimpleName());
            }
        }
        Set<String> listed = GroovyShapes.NODE_TYPES.stream().map(Class::getSimpleName).collect(Collectors.toSet());
        concrete.removeAll(listed);
        // Only created by later phases, or never by the parser.
        assertEquals(Set.of("FieldExpression", "Statement"), concrete);

        Set<String> skipped = new HashSet<>();
        for (Class<?> node : GroovyShapes.NODE_TYPES) {
            Set<String> read = GroovyShapes.readFields(node).stream()
                    .map(field -> field.getDeclaringClass().getSimpleName() + "." + field.getName()).collect(Collectors.toSet());
            for (Class<?> type = node; type != Object.class; type = type.getSuperclass()) {
                Arrays.stream(type.getDeclaredFields())
                        .filter(field -> !Modifier.isStatic(field.getModifiers()) && field.getType() != VariableScope.class)
                        .map(field -> field.getDeclaringClass().getSimpleName() + "." + field.getName())
                        .filter(name -> !read.contains(name)).forEach(skipped::add);
            }
        }
        assertEquals(GroovyShapes.IRRELEVANT_FIELDS, skipped);

        Set<String> classFields = Arrays.stream(ClassNode.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers())).map(field -> field.getName()).collect(Collectors.toSet());
        assertEquals(GroovyShapes.KNOWN_CLASS_NODE_FIELDS, classFields);
    }

    private static List<Class<?>> parserClasses(String... packages) throws IOException, ClassNotFoundException {
        URI jar = URI.create("jar:" + Expression.class.getProtectionDomain().getCodeSource().getLocation());
        List<Class<?>> classes = new ArrayList<>();
        try (var files = FileSystems.newFileSystem(jar, Map.of())) {
            for (String name : packages) {
                try (var entries = Files.list(files.getPath(name))) {
                    for (var entry : entries.filter(it -> it.toString().endsWith(".class")).toList()) {
                        String path = entry.toString().replaceFirst("^/", "").replace(".class", "");
                        classes.add(Class.forName(path.replace('/', '.'), false, Expression.class.getClassLoader()));
                    }
                }
            }
        }
        return classes;
    }
}
