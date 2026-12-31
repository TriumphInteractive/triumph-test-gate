package com.triumphinteractive.testgate.proof;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.ConstructorNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.GStringExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.control.SourceUnit;

/**
 * Derives mutants from the main sources of a fixture, without knowing what they do or which tests cover them: every
 * method throws, every literal changes, every template shows another text. Order and ids depend only on the sources.
 */
final class MutantGenerator {

    static final String GENERATED = "GENERATED";

    /** {@code if (true)} keeps the statements behind it reachable for the Java compiler. */
    private static final String THROW = " if (true) throw new IllegalStateException(\"mutant\"); ";
    private static final Pattern OPENING_TAG =
            Pattern.compile("<[A-Za-z][\\w:-]*(?:\\s+[^\\s=>/\"']+(?:\\s*=\\s*(?:\"[^\"]*\"|'[^']*'))?)*\\s*>");
    /** Everything in a template that is not text: comments, directives, scripts, expressions, and tags. */
    private static final Pattern MARKUP = Pattern.compile("<!--.*?-->|<%.*?%>|%\\{.*?}%|<!\\w[^>]*>"
            + "|<(script|style|title)\\b.*?</\\1>|\\$\\{[^}]*}|\\[\\[.*?]]|\\[\\(.*?\\)]|&\\w+;"
            + "|" + OPENING_TAG.pattern() + "|</?[A-Za-z][^>]*>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD = Pattern.compile("[A-Za-z]{2,}");
    private static final Pattern REPLACED_CONTENT = Pattern.compile("\\bth:(text|utext|replace|insert|include|remove)\\b");

    private record Change(int offset, int end, String replacement, String kind) {
    }

    private final Path project;
    private final List<Mutant> mutants = new ArrayList<>();
    private String source;
    private int[] lines;
    /** By offset and kind: some nodes of the Groovy tree are visited twice. */
    private Map<String, Change> changes;

    private MutantGenerator(Path project) {
        this.project = project;
    }

    static List<Mutant> generate(Path project) throws IOException {
        MutantGenerator generator = new MutantGenerator(project);
        for (Path file : generator.mainSources()) {
            generator.read(file);
        }
        return generator.mutants;
    }

    private List<Path> mainSources() throws IOException {
        TreeSet<String> paths = new TreeSet<>();
        List<Path> roots = new ArrayList<>(List.of(project.resolve("src/main"), project.resolve("grails-app")));
        try (Stream<Path> projects = Files.list(project)) {
            projects.filter(other -> Files.exists(other.resolve("build.gradle")))
                    .forEach(other -> roots.addAll(List.of(other.resolve("src/main"), other.resolve("grails-app"))));
        }
        for (Path root : roots) {
            if (Files.isDirectory(root)) {
                try (Stream<Path> files = Files.walk(root)) {
                    files.filter(Files::isRegularFile).map(file -> relative(file))
                            .filter(path -> path.matches(".*\\.(java|groovy|html|gsp)")).forEach(paths::add);
                }
            }
        }
        return paths.stream().map(project::resolve).toList();
    }

    private String relative(Path file) {
        return project.relativize(file).toString().replace('\\', '/');
    }

    private void read(Path file) throws IOException {
        source = Files.readString(file);
        lines = lineStarts(source);
        changes = new TreeMap<>();
        String path = relative(file);
        if (path.endsWith(".java")) {
            readJava(path);
        } else if (path.endsWith(".groovy")) {
            readGroovy(path);
        } else {
            readTemplate();
        }
        Map<String, Integer> used = new TreeMap<>();
        for (Change change : changes.values()) {
            String id = path + ":" + line(change.offset()) + ":" + change.kind();
            int count = used.merge(id, 1, Integer::sum);
            String text = source.substring(0, change.offset()) + change.replacement() + source.substring(change.end());
            // The whole file is the text to find, so an edit needs no unique context.
            mutants.add(new Mutant(count == 1 ? id : id + "." + count, change.kind(), GENERATED, new TreeSet<>(),
                    List.of(new Mutant.Edit(path, source, text))));
        }
    }

    private void change(int offset, int end, String replacement, String kind) {
        changes.putIfAbsent(String.format(Locale.ROOT, "%09d %s", offset, kind),
                new Change(offset, end, replacement, kind));
    }

    private void insert(int offset, String text, String kind) {
        change(offset, offset, text, kind);
    }

    // Java

    private void readJava(String path) {
        LanguageLevel[] levels = LanguageLevel.values();
        ParserConfiguration configuration = new ParserConfiguration().setLanguageLevel(levels[levels.length - 1]);
        ParseResult<CompilationUnit> result = new JavaParser(configuration).parse(source);
        CompilationUnit unit = result.getResult().filter(parsed -> result.isSuccessful())
                .orElseThrow(() -> new IllegalStateException(path + ": " + result.getProblems()));
        unit.findAll(MethodDeclaration.class).forEach(method -> method.getBody().ifPresent(this::throwAtStart));
        unit.findAll(ConstructorDeclaration.class).forEach(constructor -> throwAtStart(constructor.getBody()));
        unit.findAll(CompactConstructorDeclaration.class).forEach(constructor -> throwAtStart(constructor.getBody()));
        unit.findAll(LiteralExpr.class).forEach(this::changeLiteral);
    }

    private void throwAtStart(BlockStmt body) {
        boolean delegates = body.getStatements().getFirst()
                .filter(ExplicitConstructorInvocationStmt.class::isInstance).isPresent();
        insert(delegates ? end(body.getStatement(0)) : begin(body) + 1, THROW, "throw");
    }

    private void changeLiteral(LiteralExpr literal) {
        int begin = begin(literal);
        int end = end(literal);
        if (literal instanceof TextBlockLiteralExpr) {
            insert(end - 3, "x", "string");
        } else if (literal instanceof StringLiteralExpr) {
            insert(end - 1, "x", "string");
        } else if (literal instanceof BooleanLiteralExpr bool) {
            change(begin, end, String.valueOf(!bool.getValue()), "boolean");
        } else if (literal instanceof IntegerLiteralExpr || literal instanceof LongLiteralExpr
                || literal instanceof DoubleLiteralExpr) {
            change(begin, end, "(" + source.substring(begin, end) + " + 1)", "number");
        }
    }

    private int begin(Node node) {
        return offset(node.getBegin().orElseThrow());
    }

    private int end(Node node) {
        return offset(node.getEnd().orElseThrow()) + 1;
    }

    private int offset(Position position) {
        return offset(position.line, position.column);
    }

    // Groovy

    private void readGroovy(String path) {
        org.codehaus.groovy.control.CompilationUnit unit = new org.codehaus.groovy.control.CompilationUnit();
        unit.addSource(path, source);
        unit.compile(Phases.CONVERSION);
        for (ClassNode type : unit.getAST().getClasses()) {
            type.visitContents(new GroovyVisitor());
        }
    }

    private final class GroovyVisitor extends ClassCodeVisitorSupport {

        @Override
        protected SourceUnit getSourceUnit() {
            return null;
        }

        @Override
        public void visitConstructor(ConstructorNode constructor) {
            throwAtStart(constructor);
            super.visitConstructor(constructor);
        }

        @Override
        public void visitMethod(MethodNode method) {
            throwAtStart(method);
            super.visitMethod(method);
        }

        private void throwAtStart(MethodNode method) {
            if (!(method.getCode() instanceof BlockStatement body) || body.getLineNumber() < 1) {
                return;
            }
            int brace = begin(body);
            if (source.charAt(brace) != '{') {
                return;
            }
            Statement first = body.getStatements().isEmpty() ? null : body.getStatements().get(0);
            boolean delegates = first instanceof ExpressionStatement statement
                    && statement.getExpression() instanceof ConstructorCallExpression call && call.isSpecialCall();
            insert(delegates ? end(first) : brace + 1, delegates ? ";" + THROW : THROW, "throw");
        }

        /** Actions and tags can be closures. They are methods for the framework, so they get a mutant as well. */
        @Override
        public void visitField(FieldNode field) {
            if (field.getInitialExpression() instanceof ClosureExpression closure && closure.getLineNumber() > 0) {
                int begin = begin(closure);
                int body = closure.getCode() instanceof BlockStatement block && !block.getStatements().isEmpty()
                        ? begin(block.getStatements().get(0)) : begin + 1;
                int arrow = source.substring(begin, body).lastIndexOf("->");
                insert(arrow < 0 ? begin + 1 : begin + arrow + 2, THROW, "throw");
            }
            super.visitField(field);
        }

        @Override
        public void visitConstantExpression(ConstantExpression constant) {
            if (constant.getLineNumber() > 0) {
                int begin = begin(constant);
                int end = end(constant);
                Object value = constant.getValue();
                String text = begin < end ? source.substring(begin, end) : "";
                if (value instanceof String && isQuoted(text)) {
                    insert(end - quotes(text), "x", "string");
                } else if (value instanceof Boolean bool && text.equals(value.toString())) {
                    change(begin, end, String.valueOf(!bool), "boolean");
                } else if (value instanceof Number && text.matches("[0-9.][\\w.]*")) {
                    change(begin, end, "(" + text + " + 1)", "number");
                }
            }
            super.visitConstantExpression(constant);
        }

        @Override
        public void visitGStringExpression(GStringExpression string) {
            if (string.getLineNumber() > 0) {
                String text = source.substring(begin(string), end(string));
                if (isQuoted(text)) {
                    insert(end(string) - quotes(text), "x", "string");
                }
            }
            // The fixed parts are constants without quotes, only the values can contain literals of their own.
            string.getValues().forEach((Expression value) -> value.visit(this));
        }
    }

    private static boolean isQuoted(String text) {
        return text.length() > 1 && (text.charAt(0) == '"' || text.charAt(0) == '\'')
                && text.charAt(text.length() - 1) == text.charAt(0);
    }

    private static int quotes(String text) {
        return text.length() > 5 && (text.startsWith("\"\"\"") || text.startsWith("'''")) ? 3 : 1;
    }

    private int begin(ASTNode node) {
        return offset(node.getLineNumber(), node.getColumnNumber());
    }

    private int end(ASTNode node) {
        return offset(node.getLastLineNumber(), node.getLastColumnNumber());
    }

    // Templates

    /** Changes the first word that a reader sees, or adds one at the start of the first element that has none. */
    private void readTemplate() {
        Matcher body = Pattern.compile("<body\\b", Pattern.CASE_INSENSITIVE).matcher(source);
        int start = body.find() ? body.start() : 0;
        Matcher markup = MARKUP.matcher(source).region(start, source.length());
        int text = start;
        int inside = -1;
        boolean replaced = false;
        while (true) {
            boolean found = markup.find();
            int end = found ? markup.start() : source.length();
            Matcher word = WORD.matcher(source).region(text, end);
            if (!replaced && word.find()) {
                insert(word.end(), "Mutant", "text");
                return;
            }
            if (!found) {
                break;
            }
            text = markup.end();
            if (OPENING_TAG.matcher(markup.group()).matches()) {
                replaced = REPLACED_CONTENT.matcher(markup.group()).find();
                String name = markup.group().toLowerCase(Locale.ROOT);
                if (inside < 0 && !replaced && !name.matches("(?s)<(html|head|meta|link|input|br|hr|img|g:|ul|table|tr).*")) {
                    inside = markup.end();
                }
            } else if (markup.group().startsWith("</")) {
                replaced = false;
            }
        }
        insert(inside < 0 ? source.length() : inside, "Mutant", "text");
    }

    // Positions

    private static int[] lineStarts(String text) {
        List<Integer> starts = new ArrayList<>(List.of(0));
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    private int offset(int line, int column) {
        return lines[line - 1] + column - 1;
    }

    private int line(int offset) {
        int line = 0;
        while (line < lines.length && lines[line] <= offset) {
            line++;
        }
        return line;
    }
}
