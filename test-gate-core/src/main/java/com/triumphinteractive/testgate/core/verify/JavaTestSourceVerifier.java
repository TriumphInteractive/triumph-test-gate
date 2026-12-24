package com.triumphinteractive.testgate.core.verify;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.Problem;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.Node.Parsedness;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.PackageDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.LiteralStringValueExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.metamodel.PropertyMetaModel;
import com.triumphinteractive.testgate.core.verify.SourceModel.MemberModel;
import com.triumphinteractive.testgate.core.verify.SourceModel.TypeModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Compares JavaParser syntax trees. Names are never resolved outside of the file, so doubt means rejection. */
public final class JavaTestSourceVerifier extends AbstractSourceVerifier<CompilationUnit, Node> {

    /** Marks a name in a {@link SourceModel} that is called as a method; Java keeps methods and variables apart. */
    private static final String METHOD = "()";

    /** The compiler may stop reading here, the parser does not. */
    private static final Pattern END_OF_INPUT = Pattern.compile("\\x1A|\\\\u+001a", Pattern.CASE_INSENSITIVE);

    private static final Set<String> OBJECT_METHODS =
            Set.of("clone", "equals", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");

    private final ProjectClasses projectClasses;

    public JavaTestSourceVerifier() {
        this(null);
    }

    /** @param projectClasses {@code null} if they are not known */
    public JavaTestSourceVerifier(ProjectClasses projectClasses) {
        this.projectClasses = projectClasses;
    }

    @Override
    public String extension() {
        return "java";
    }

    @Override
    CompilationUnit parseSource(String fileName, String source) {
        if (END_OF_INPUT.matcher(source).find()) {
            throw new Rejection("it contains the end of input character U+001A");
        }
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(newestLanguageLevel())
                .setPreprocessUnicodeEscapes(true)
                .setAttributeComments(false)
                .setStoreTokens(false);
        ParseResult<CompilationUnit> result = new JavaParser(configuration).parse(source.replace('\r', '\n'));
        if (!result.isSuccessful() || result.getResult().isEmpty()) {
            throw new Rejection(result.getProblems().stream().map(Problem::getMessage).findFirst()
                    .flatMap(message -> message.lines().findFirst()).orElse("unknown problem"));
        }
        return result.getResult().get();
    }

    static LanguageLevel newestLanguageLevel() {
        LanguageLevel[] levels = LanguageLevel.values();
        return levels[levels.length - 1];
    }

    @Override
    SourceModel<Node> model(CompilationUnit unit) {
        List<TypeModel<Node>> types = unit.getTypes().stream().map(this::type).toList();
        return new SourceModel<>(shape(unit, Set.of("imports", "types")), types, names(unit));
    }

    private TypeModel<Node> type(TypeDeclaration<?> type) {
        List<MemberModel<Node>> members = type.getMembers().stream().map(this::member).toList();
        return new TypeModel<>(type.getNameAsString(), shape(type, Set.of("members")), members, type);
    }

    private MemberModel<Node> member(BodyDeclaration<?> member) {
        if (member instanceof TypeDeclaration<?> declaration) {
            TypeModel<Node> type = type(declaration);
            return new MemberModel<>("type '" + type.name() + "'", "type " + type.name(), type.header(), type, member);
        }
        String shape = shape(member, Set.of());
        if (member instanceof CallableDeclaration<?> callable) {
            String signature = callable.getParameters().stream()
                    .map(parameter -> shape(parameter.getType(), Set.of()) + parameter.isVarArgs())
                    .collect(Collectors.joining(","));
            String kind = !(member instanceof MethodDeclaration method) ? "constructor"
                    : annotations(method).stream().anyMatch(KnownAnnotations::isTest) ? "test" : "method";
            String space = kind.equals("constructor") ? "constructor " : "method ";
            String name = callable.getNameAsString();
            return new MemberModel<>(kind + " '" + name + "'", space + name + signature, shape, null, member);
        }
        String label = switch (member) {
            case FieldDeclaration field -> "field '" + field.getVariables().stream()
                    .map(variable -> variable.getNameAsString()).collect(Collectors.joining(", ")) + "'";
            case CompactConstructorDeclaration constructor -> "constructor '" + constructor.getNameAsString() + "'";
            case AnnotationMemberDeclaration element -> "element '" + element.getNameAsString() + "'";
            case InitializerDeclaration initializer ->
                    initializer.isStatic() ? "static initializer" : "instance initializer";
            default -> throw new Rejection("unknown kind of member: " + member.getClass().getSimpleName());
        };
        return new MemberModel<>(label, label, shape, null, member);
    }

    /** Driven by the parser's own meta model, so that no property of any node type can be forgotten here. */
    private static String shape(Node node, Set<String> without) {
        ShapeBuilder shape = new ShapeBuilder();
        append(shape, node, without);
        return shape.toString();
    }

    private static void append(ShapeBuilder shape, Node node, Set<String> without) {
        if (node.getParsed() == Parsedness.UNPARSABLE) {
            throw new Rejection("source contains an unparsable part");
        }
        shape.open(node.getClass().getSimpleName());
        for (PropertyMetaModel property : node.getMetaModel().getAllPropertyMetaModels()) {
            if (!property.getName().equals("comment") && !without.contains(property.getName())) {
                shape.property(property.getName());
                Object value = property.getValue(node);
                if (value instanceof String name && !(node instanceof LiteralStringValueExpr)
                        && name.codePoints().anyMatch(Character::isIdentifierIgnorable)) {
                    // The compiler drops these characters, so the name is equal to one that looks different here.
                    throw new Rejection("an identifier contains an ignorable character: '" + printable(name) + "'");
                }
                appendValue(shape, value);
            }
        }
        shape.close();
    }

    private static String printable(String name) {
        StringBuilder text = new StringBuilder();
        name.codePoints().forEach(character -> {
            if (Character.isIdentifierIgnorable(character)) {
                text.append("<U+%04X>".formatted(character));
            } else {
                text.appendCodePoint(character);
            }
        });
        return text.toString();
    }

    private static void appendValue(ShapeBuilder shape, Object value) {
        switch (value) {
            case null -> shape.absent();
            case Optional<?> optional -> appendValue(shape, optional.orElse(null));
            case Node node -> append(shape, node, Set.of());
            case NodeList<?> nodes -> {
                shape.open("list");
                nodes.forEach(node -> appendValue(shape, node));
                shape.close();
            }
            case String string -> shape.value(string);
            case Boolean flag -> shape.value(flag);
            case Enum<?> constant -> shape.value(constant.name());
            default -> throw new Rejection("unknown syntax: " + value.getClass().getSimpleName());
        }
    }

    private static Set<String> names(CompilationUnit unit) {
        Set<String> names = new HashSet<>();
        for (ImportDeclaration declaration : unit.getImports()) {
            if (!declaration.isAsterisk() && !declaration.isModule()) {
                names.add(declaration.getName().getIdentifier());
                names.add(declaration.getName().getIdentifier() + METHOD);
            }
        }
        unit.getPackageDeclaration().ifPresent(declaration -> declaration.getAnnotations()
                .forEach(annotation -> annotation.walk(node -> addNames(names, node))));
        for (TypeDeclaration<?> type : unit.getTypes()) {
            type.walk(node -> addNames(names, node));
        }
        return names;
    }

    private static void addNames(Set<String> names, Node node) {
        switch (node) {
            case SimpleName name -> {
                boolean called = name.getParentNode()
                        .filter(parent -> parent instanceof MethodCallExpr call && call.getName() == name).isPresent();
                names.add(name.getIdentifier() + (called ? METHOD : ""));
            }
            case Name name -> names.add(name.getIdentifier());
            case MethodReferenceExpr reference -> names.add(reference.getIdentifier() + METHOD);
            case StringLiteralExpr literal -> addLiteral(names, literal);
            case TextBlockLiteralExpr literal -> addLiteral(names, literal);
            default -> {
            }
        }
    }

    private static void addLiteral(Set<String> names, LiteralStringValueExpr literal) {
        Set<String> referred = new HashSet<>();
        CapturableNames.addLiteral(referred, literal.getValue());
        referred.forEach(name -> names.add(name + METHOD));
    }

    @Override
    void compareImports(CompilationUnit base, CompilationUnit head, Set<String> baseNames) {
        Map<String, ImportDeclaration> added = new LinkedHashMap<>();
        head.getImports().forEach(declaration -> added.put(shape(declaration, Set.of()), declaration));
        for (ImportDeclaration declaration : base.getImports()) {
            if (added.get(shape(declaration, Set.of())) == null) {
                throw new Rejection("import '" + declaration.getNameAsString() + "' was removed or changed");
            }
        }
        base.getImports().forEach(declaration -> added.remove(shape(declaration, Set.of())));
        for (ImportDeclaration declaration : added.values()) {
            String name = declaration.getName().getIdentifier();
            // What an import on demand brings is unknown here: a type can hide the first part of a package-qualified
            // name, and a static method can fit an existing call better.
            boolean safe = !declaration.isModule() && !declaration.isAsterisk() && !baseNames.contains(name)
                    && !(declaration.isStatic() && baseNames.contains(name + METHOD));
            if (!safe) {
                throw new Rejection("added import '" + declaration.getNameAsString()
                        + "' can change the meaning of an existing name");
            }
        }
    }

    @Override
    boolean isExtension(CompilationUnit head, TypeModel<Node> headType, MemberModel<Node> base,
                        MemberModel<Node> changed) {
        return false;
    }

    @Override
    void checkAddition(Addition<CompilationUnit, Node> addition) {
        MemberModel<Node> added = addition.added();
        boolean inClass = addition.owner().node() instanceof ClassOrInterfaceDeclaration owner && !owner.isInterface();
        if (inClass && added.node() instanceof MethodDeclaration method) {
            checkMethod(addition, method);
        } else if (inClass && added.node() instanceof ClassOrInterfaceDeclaration type) {
            checkNestedType(addition, type);
        } else {
            throw new Rejection("added " + added.label() + " is not a test");
        }
    }

    private void checkMethod(Addition<CompilationUnit, Node> addition, MethodDeclaration method) {
        String label = "added " + addition.added().label();
        String name = method.getNameAsString();
        List<String> annotations = annotations(method);
        if (annotations.stream().noneMatch(KnownAnnotations::isTest)) {
            throw new Rejection(label + " is not a test");
        }
        requireKnown(label, annotations.stream().filter(it -> !KnownAnnotations.isAllowedOnTest(it)).toList());
        requireKnownInside(label, method);
        boolean plain = method.getModifiers().stream().map(Modifier::getKeyword).allMatch(keyword ->
                keyword == Modifier.Keyword.PUBLIC || keyword == Modifier.Keyword.PROTECTED
                        || keyword == Modifier.Keyword.FINAL);
        if (!plain || method.getBody().isEmpty()) {
            throw new Rejection(label + " has modifiers that a test cannot have");
        }
        ClassOrInterfaceDeclaration owner = (ClassOrInterfaceDeclaration) addition.owner().node();
        rejectAbstractOwner(label, owner);
        List<String> enclosing = binaryNames(addition);
        requireNoSubclass(label, projectClasses, enclosing);
        boolean inherits = !owner.getExtendedTypes().isEmpty() || !owner.getImplementedTypes().isEmpty();
        if (inherits && (projectClasses == null || !projectClasses.inheritsNoMethod(enclosing.getLast(), name))) {
            throw new Rejection(label + " could override a method of a supertype of '" + addition.owner().name() + "'");
        }
        if (OBJECT_METHODS.contains(name)) {
            throw new Rejection(label + " overrides or overloads a method of Object");
        }
        boolean overload = owner.getMethodsByName(name).size() > 1;
        if (overload || addition.base().names().contains(name + METHOD)) {
            throw new Rejection(label + " could be called by existing code or overloads an existing method");
        }
        if (addition.enclosing().stream().map(type -> (NodeWithAnnotations<?>) type.node())
                .flatMap(type -> annotations(type).stream()).anyMatch(KnownAnnotations::fixesMethodOrder)
                || hasProjectAnnotation(projectClasses, enclosing, KnownAnnotations::fixesMethodOrder)) {
            throw new Rejection(label + " changes the fixed test order of '" + addition.owner().name() + "'");
        }
    }

    private void checkNestedType(Addition<CompilationUnit, Node> addition, ClassOrInterfaceDeclaration type) {
        String label = "added " + addition.added().label();
        List<String> annotations = annotations(type);
        if (type.isInterface() || type.isStatic() || type.isAbstract() || !annotations.contains(KnownAnnotations.NESTED)) {
            throw new Rejection(label + " is not a nested test class");
        }
        requireKnown(label, annotations.stream().filter(it -> !KnownAnnotations.isAllowedOnType(it)).toList());
        requireKnownInside(label, type);
        checkContents(label, type);
        rejectAbstractOwner(label, (ClassOrInterfaceDeclaration) addition.owner().node());
        List<String> enclosing = binaryNames(addition);
        requireNoSubclass(label, projectClasses, enclosing);
        requireNoInheritedClass(label, projectClasses, enclosing, type.getNameAsString());
        if (addition.base().names().contains(type.getNameAsString())) {
            throw new Rejection(label + " can change the meaning of an existing name");
        }
        if (addition.enclosing().stream().map(outer -> (NodeWithAnnotations<?>) outer.node())
                .flatMap(outer -> annotations(outer).stream()).anyMatch(KnownAnnotations::fixesClassOrder)
                || hasProjectAnnotation(projectClasses, enclosing, KnownAnnotations::fixesClassOrder)) {
            throw new Rejection(label + " changes the fixed class order of '" + addition.owner().name() + "'");
        }
    }

    private static List<String> binaryNames(Addition<CompilationUnit, Node> addition) {
        List<String> names = new ArrayList<>();
        String prefix = addition.head().getPackageDeclaration().map(it -> it.getNameAsString() + ".").orElse("");
        for (TypeModel<Node> type : addition.enclosing()) {
            names.add(prefix + type.name());
            prefix = names.getLast() + "$";
        }
        return names;
    }

    private static void rejectAbstractOwner(String label, ClassOrInterfaceDeclaration owner) {
        if (owner.isAbstract()) {
            throw new Rejection(label + " can change the meaning of a name in a subclass of '" + owner.getNameAsString() + "'");
        }
    }

    /** Rejects what could run before the tests of the new class: inherited annotations and static state. */
    private void checkContents(String label, TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration declaration
                && annotations(type).contains(KnownAnnotations.NESTED)
                && !(declaration.getExtendedTypes().isEmpty() && declaration.getImplementedTypes().isEmpty())) {
            throw new Rejection(label + " could inherit annotations from a supertype of '" + type.getNameAsString() + "'");
        }
        boolean allStatic = type instanceof ClassOrInterfaceDeclaration declaration && declaration.isInterface();
        for (BodyDeclaration<?> member : type.getMembers()) {
            boolean initializes = switch (member) {
                case InitializerDeclaration initializer -> initializer.isStatic();
                case FieldDeclaration field -> (allStatic || field.isStatic()) && !field.getVariables().stream()
                        .allMatch(variable -> variable.getInitializer().map(JavaTestSourceVerifier::isLiteral).orElse(true));
                default -> false;
            };
            if (initializes) {
                throw new Rejection(label + " initializes static state in '" + type.getNameAsString() + "'");
            }
            if (member instanceof TypeDeclaration<?> nested) {
                checkContents(label, nested);
            }
        }
    }

    private static boolean isLiteral(Expression value) {
        return value instanceof LiteralExpr || value instanceof UnaryExpr unary && unary.getExpression() instanceof LiteralExpr;
    }

    private void requireKnownInside(String label, Node added) {
        CompilationUnit unit = added.findCompilationUnit().orElseThrow();
        requireKnown(label, added.findAll(AnnotationExpr.class).stream()
                .map(annotation -> resolve(unit, annotation.getNameAsString()))
                .filter(it -> !KnownAnnotations.isAllowedInside(it)).toList());
    }

    private static void requireKnown(String label, List<String> unknown) {
        if (!unknown.isEmpty()) {
            throw new Rejection(label + " has the annotation '" + unknown.getFirst() + "', which can affect other tests");
        }
    }

    private List<String> annotations(NodeWithAnnotations<?> node) {
        CompilationUnit unit = ((Node) node).findCompilationUnit().orElseThrow();
        List<String> names = new ArrayList<>();
        node.getAnnotations().forEach(annotation -> names.add(resolve(unit, annotation.getNameAsString())));
        return names;
    }

    private String resolve(CompilationUnit unit, String name) {
        Map<String, String> imports = new HashMap<>();
        List<String> packages = new ArrayList<>();
        for (ImportDeclaration declaration : unit.getImports()) {
            if (!declaration.isAsterisk() && !declaration.isModule()) {
                imports.putIfAbsent(declaration.getName().getIdentifier(), declaration.getNameAsString());
            } else if (declaration.isAsterisk() && !declaration.isStatic()) {
                packages.add(declaration.getNameAsString());
            }
        }
        Set<String> declared = new HashSet<>();
        unit.walk(node -> {
            if (node instanceof TypeDeclaration<?> type) {
                declared.add(type.getNameAsString());
            }
        });
        String packageName = unit.getPackageDeclaration().map(PackageDeclaration::getNameAsString).orElse("");
        return new NameResolution(projectClasses, packageName, imports, declared, packages, List.of(), false, false)
                .resolve(name);
    }
}
