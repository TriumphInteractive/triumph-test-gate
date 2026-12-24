package com.triumphinteractive.testgate.core.verify;

import com.triumphinteractive.testgate.core.verify.SourceModel.MemberModel;
import com.triumphinteractive.testgate.core.verify.SourceModel.TypeModel;
import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.AnnotatedNode;
import org.codehaus.groovy.ast.AnnotationNode;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.ConstructorNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.ImportNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.PropertyNode;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClassExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.ListExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.UnaryMinusExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.ErrorCollector;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.syntax.Types;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares Groovy syntax trees after the conversion phase, with the rules of Spock and JUnit. No class is resolved and
 * no transformation runs, because a {@link SourceUnit} is used without a compilation unit.
 */
public final class GroovyTestSourceVerifier extends AbstractSourceVerifier<ModuleNode, ASTNode> {

    /** Marks, in {@link SourceModel#names()}, a call whose method name is computed at run time. */
    private static final String DYNAMIC_CALL = "(dynamic call)";

    private static final Set<String> FEATURE_LABELS =
            Set.of("setup", "given", "when", "then", "expect", "cleanup", "where");

    /** Compared in lower case. Spock and JUnit 3 find these by name. */
    private static final Set<String> FIXTURES = Set.of("setup", "cleanup", "setupspec", "cleanupspec", "teardown");

    /** Called by Groovy itself, without a visible call in the source. */
    private static final Set<String> IMPLICIT_METHODS = Set.of(
            "and", "asBoolean", "asType", "bitwiseNegate", "call", "clone", "close", "compareTo", "contains", "div",
            "doCall", "equals", "finalize", "getAt", "getClass", "getMetaClass", "getProperty", "hashCode", "implies",
            "intdiv", "invokeMethod", "isCase", "isNotCase", "iterator", "leftShift", "main", "methodMissing", "minus", "mod",
            "multiply", "negative", "next", "notify", "notifyAll", "or", "plus", "positive", "power", "previous",
            "propertyMissing", "putAt", "remainder", "rightShift", "rightShiftUnsigned", "run", "setMetaClass", "setProperty",
            "toString", "wait", "xor", "$static_methodMissing", "$static_propertyMissing");

    private final ProjectClasses projectClasses;

    public GroovyTestSourceVerifier() {
        this(null);
    }

    /** @param projectClasses {@code null} if they are not known */
    public GroovyTestSourceVerifier(ProjectClasses projectClasses) {
        this.projectClasses = projectClasses;
    }

    @Override
    public String extension() {
        return "groovy";
    }

    @Override
    ModuleNode parseSource(String fileName, String source) {
        CompilerConfiguration configuration = new CompilerConfiguration();
        String name = fileName == null ? "Test.groovy" : fileName;
        SourceUnit unit = new SourceUnit(name, source, configuration, null, new ErrorCollector(configuration));
        try {
            unit.parse();
            unit.completePhase();
            unit.nextPhase();
            unit.convert();
        } catch (CompilationFailedException failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            throw new Rejection(message.replace(name + ": ", "line ").lines().map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("startup failed")).findFirst().orElse("unknown"));
        }
        if (unit.getErrorCollector().hasErrors()) {
            throw new Rejection("the parser reported an error");
        }
        return unit.getAST();
    }

    @Override
    SourceModel<ASTNode> model(ModuleNode module) {
        // Must come first: the module turns statements outside of classes into a script class on demand.
        if (!module.getStatementBlock().isEmpty() || !module.getMethods().isEmpty()) {
            throw new Rejection("a script with code outside of a class cannot be verified");
        }
        Set<String> names = new HashSet<>();
        GroovyShapes shapes = new GroovyShapes(names);
        List<ClassNode> classes = module.getClasses();
        List<TypeModel<ASTNode>> types = classes.stream()
                .filter(type -> type.getOuterClass() == null).map(type -> type(shapes, type)).toList();
        for (ClassNode type : classes) {
            if (!shapes.visited().contains(type)) {
                throw new Rejection("type '" + type.getName() + "' is at a place that cannot be verified");
            }
        }
        if (shapes.dynamicCalls()) {
            names.add(DYNAMIC_CALL);
        }
        module.getImports().forEach(it -> names.add(it.getAlias()));
        module.getStaticImports().values().forEach(it -> names.add(it.getAlias()));
        // Groovy resolves the types of imports like other names, so an import can capture the package of another one.
        Stream.of(singleImports(module), module.getStaticStarImports().values()).flatMap(Collection::stream)
                .forEach(it -> names.add(it.getClassName().split("\\.")[0]));
        module.getStarImports().forEach(it -> names.add(it.getPackageName().split("\\.")[0]));
        return new SourceModel<>(shapes.shape(module.getPackage()), types, names);
    }

    private TypeModel<ASTNode> type(GroovyShapes shapes, ClassNode type) {
        String header = shapes.typeHeader(type);
        List<MemberModel<ASTNode>> members =
                GroovyShapes.members(type).stream().map(member -> member(shapes, type, member)).toList();
        return new TypeModel<>(GroovyShapes.simpleName(type), header, members, type);
    }

    private MemberModel<ASTNode> member(GroovyShapes shapes, ClassNode owner, ASTNode member) {
        String label = switch (member) {
            case PropertyNode property -> "field '" + property.getName() + "'";
            case FieldNode field -> "field '" + field.getName() + "'";
            case ConstructorNode constructor -> "constructor '" + GroovyShapes.simpleName(owner) + "'";
            case MethodNode method when method.isStaticConstructor() -> "static initializer";
            case MethodNode method -> methodKind(owner, method) + " '" + method.getName() + "'";
            case Statement initializer -> "instance initializer";
            case ClassNode nested -> "type '" + GroovyShapes.simpleName(nested) + "'";
            default -> throw new Rejection("unknown kind of member: " + member.getClass().getSimpleName());
        };
        if (member instanceof ClassNode nested) {
            TypeModel<ASTNode> type = type(shapes, nested);
            return new MemberModel<>(label, label, type.header(), type, member);
        }
        if (member instanceof MethodNode method) {
            String key = (method instanceof ConstructorNode ? "constructor " : "method ") + method.getName()
                    + Arrays.stream(method.getParameters()).map(it -> shapes.shape(it.getType()))
                    .collect(Collectors.joining(","));
            return new MemberModel<>(label, key, methodShape(shapes, method), null, member);
        }
        return new MemberModel<>(label, label, shapes.shape(member), null, member);
    }

    private static String methodKind(ClassNode owner, MethodNode method) {
        if (isFixture(method)) {
            return "fixture";
        }
        return owner.getUnresolvedSuperClass(false) != null && hasFeatureLabel(method) ? "feature" : "method";
    }

    private static String methodShape(GroovyShapes shapes, MethodNode method) {
        if (!(method.getCode() instanceof BlockStatement block)) {
            return shapes.shape(method);
        }
        WhereBlock where = WhereBlock.of(block.getStatements());
        return shapes.methodHeader(method) + shapes.shape(block.getStatementLabels()) + shapes.shape(where.body())
                + shapes.shape(where.lines());
    }

    private static List<Statement> statements(MethodNode method) {
        return method.getCode() instanceof BlockStatement block ? block.getStatements() : List.of();
    }

    private static boolean hasFeatureLabel(MethodNode method) {
        return statements(method).stream().map(Statement::getStatementLabels)
                .anyMatch(labels -> labels != null && labels.stream().anyMatch(FEATURE_LABELS::contains));
    }

    private static boolean isFixture(MethodNode method) {
        return FIXTURES.contains(method.getName().toLowerCase(Locale.ROOT));
    }

    @Override
    void compareImports(ModuleNode base, ModuleNode head, Set<String> baseNames) {
        // On-demand imports are searched in order, before the default imports of Groovy, and an unknown name is no
        // compile error but a dynamic property. Any new one may therefore capture an existing name.
        requireSame(base.getStarImports(), head.getStarImports());
        requireSame(base.getModuleStarImports(), head.getModuleStarImports());
        requireSame(base.getStaticStarImports().values(), head.getStaticStarImports().values());

        Set<String> known = new LinkedHashSet<>();
        for (ImportNode declaration : singleImports(base)) {
            known.add(shape(declaration));
        }
        Set<String> present = singleImports(head).stream().map(this::shape).collect(Collectors.toSet());
        for (ImportNode declaration : singleImports(base)) {
            if (!present.contains(shape(declaration))) {
                throw new Rejection("import '" + text(declaration) + "' was removed or changed");
            }
        }
        for (ImportNode declaration : singleImports(head)) {
            if (known.contains(shape(declaration))) {
                continue;
            }
            Set<String> captured = declaration.isStatic() ? accessorNames(declaration.getAlias())
                    : Set.of(declaration.getAlias());
            if (!declaration.getAnnotations().isEmpty() || captured.stream().anyMatch(baseNames::contains)) {
                throw new Rejection("added import '" + text(declaration) + "' can change the meaning of an existing name");
            }
        }
    }

    private void requireSame(Collection<ImportNode> base, Collection<ImportNode> head) {
        List<String> before = base.stream().map(this::shape).toList();
        List<String> after = head.stream().map(this::shape).toList();
        if (!before.equals(after)) {
            throw new Rejection("an import on demand was added, removed, or moved, which can change the meaning of an "
                    + "existing name");
        }
    }

    private static List<ImportNode> singleImports(ModuleNode module) {
        List<ImportNode> imports = new ArrayList<>(module.getImports());
        imports.addAll(module.getStaticImports().values());
        return imports;
    }

    private String shape(ImportNode declaration) {
        return new GroovyShapes(new HashSet<>()).shape(declaration);
    }

    private static String text(ImportNode declaration) {
        return declaration.getClassName() + (declaration.isStatic() ? "." + declaration.getFieldName() : "");
    }

    /** Groovy reaches a getter through its property and the other way around. */
    private static Set<String> accessorNames(String name) {
        Set<String> names = new HashSet<>(Set.of(name));
        for (String prefix : List.of("get", "is", "set")) {
            if (name.startsWith(prefix) && name.length() > prefix.length()) {
                String property = name.substring(prefix.length());
                names.add(property);
                names.add(property.substring(0, 1).toLowerCase(Locale.ROOT) + property.substring(1));
            }
            if (!name.isEmpty()) {
                names.add(prefix + name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1));
            }
        }
        return names;
    }

    @Override
    boolean isExtension(ModuleNode head, TypeModel<ASTNode> headType, MemberModel<ASTNode> base,
                        MemberModel<ASTNode> changed) {
        if (!(base.node() instanceof MethodNode before) || !(changed.node() instanceof MethodNode after)
                || !isSpecification(head, (ClassNode) headType.node()) || !isFeature(after) || isFixture(before)
                || !(before.getCode() instanceof BlockStatement oldCode)
                || !(after.getCode() instanceof BlockStatement newCode)) {
            return false;
        }
        GroovyShapes shapes = new GroovyShapes(new HashSet<>());
        WhereBlock oldWhere = WhereBlock.of(oldCode.getStatements());
        WhereBlock newWhere = WhereBlock.of(newCode.getStatements());
        boolean ordered = annotations(head, (ClassNode) headType.node()).stream()
                .anyMatch(KnownAnnotations::fixesMethodOrder)
                || hasProjectAnnotation(projectClasses, List.of(((ClassNode) headType.node()).getName()),
                KnownAnnotations::fixesMethodOrder);
        return !ordered && annotations(head, after).stream().allMatch(KnownAnnotations::isRowNeutral)
                && shapes.methodHeader(before).equals(shapes.methodHeader(after))
                && shapes.shape(oldCode.getStatementLabels()).equals(shapes.shape(newCode.getStatementLabels()))
                && shapes.shape(oldWhere.body()).equals(shapes.shape(newWhere.body()))
                && oldWhere.isExtendedBy(newWhere, shapes::shape);
    }

    @Override
    void checkAddition(Addition<ModuleNode, ASTNode> addition) {
        ClassNode owner = (ClassNode) addition.owner().node();
        String label = "added " + addition.added().label();
        boolean inClass = !owner.isInterface() && !owner.isEnum() && !owner.isRecord()
                && annotations(addition.head(), owner).stream()
                .noneMatch(it -> KnownAnnotations.simpleName(it).equals("Trait"));
        if (inClass && addition.added().node() instanceof ClassNode type) {
            checkNestedType(addition, label, type);
        } else if (inClass && addition.added().node() instanceof MethodNode method
                && !(method instanceof ConstructorNode) && !method.isStaticConstructor()) {
            checkMethod(addition, label, owner, method);
        } else {
            throw new Rejection(label + " is not a test");
        }
    }

    private void checkMethod(Addition<ModuleNode, ASTNode> addition, String label, ClassNode owner, MethodNode method) {
        ModuleNode head = addition.head();
        String name = method.getName();
        if (isFixture(method)) {
            throw new Rejection(label + " runs around existing tests");
        }
        List<String> annotations = annotations(head, method);
        ClassNode supertype = owner.getUnresolvedSuperClass(false);
        boolean plain = supertype == null || supertype.getUnresolvedName().equals("java.lang.Object");
        boolean feature = !plain && hasFeatureLabel(method);
        if (!feature && annotations.stream().noneMatch(KnownAnnotations::isTest)) {
            throw new Rejection(label + " is not a test");
        }
        annotations.stream().filter(it -> !KnownAnnotations.isAllowedOnTest(it)).findFirst().ifPresent(it -> {
            throw new Rejection(label + " has the annotation '" + it + "', which can affect other tests");
        });
        GroovyShapes shapes = new GroovyShapes(new HashSet<>());
        member(shapes, owner, method);
        requireInert(label, head, shapes.annotations());
        if (!feature) {
            rejectAbstractOwner(label, owner);
            requireNoSubclass(label, projectClasses, binaryNames(addition));
        }
        if ((method.getModifiers() & ~(Modifier.PUBLIC | Modifier.FINAL)) != 0
                || !(method.getCode() instanceof BlockStatement)) {
            throw new Rejection(label + " has modifiers that a test cannot have");
        }
        // Spock renames the features of a specification, so they override nothing. A quoted name alone does not help:
        // any class can declare and call an ordinary method with such a name.
        boolean overrides = feature ? !isSpecification(head, owner)
                : !plain || owner.getUnresolvedInterfaces(false).length > 0;
        if (overrides) {
            throw new Rejection(label + " could override a method of a supertype of '" + addition.owner().name() + "'");
        }
        if (IMPLICIT_METHODS.contains(name)) {
            throw new Rejection(label + " would be called by Groovy itself");
        }
        Set<String> used = addition.base().names();
        boolean callable = feature ? used.contains(name)
                : used.contains(DYNAMIC_CALL) || accessorNames(name).stream().anyMatch(used::contains);
        if (callable || owner.getDeclaredMethods(name).size() > 1) {
            throw new Rejection(label + " could be called by existing code or overloads an existing method");
        }
        boolean ordered = addition.enclosing().stream().map(TypeModel::node)
                .flatMap(type -> annotations(head, (ClassNode) type).stream()).anyMatch(KnownAnnotations::fixesMethodOrder)
                || hasProjectAnnotation(projectClasses, binaryNames(addition), KnownAnnotations::fixesMethodOrder);
        if (ordered && !(feature && addition.last())) {
            throw new Rejection(label + " changes the fixed test order of '" + addition.owner().name() + "'");
        }
    }

    private void checkNestedType(Addition<ModuleNode, ASTNode> addition, String label, ClassNode type) {
        ModuleNode head = addition.head();
        List<String> annotations = annotations(head, type);
        boolean isStatic = Modifier.isStatic(type.getModifiers());
        boolean specification = isStatic && isSpecification(head, type);
        boolean nested = !isStatic && annotations.contains(KnownAnnotations.NESTED);
        if (type.isInterface() || type.isEnum() || type.isAbstract() || !specification && !nested) {
            throw new Rejection(label + " is not a nested test class");
        }
        annotations.stream().filter(it -> !KnownAnnotations.isAllowedOnType(it)).findFirst().ifPresent(it -> {
            throw new Rejection(label + " has the annotation '" + it + "', which can affect other tests");
        });
        GroovyShapes shapes = new GroovyShapes(new HashSet<>());
        type(shapes, type);
        requireInert(label, head, shapes.annotations());
        checkContents(label, head, type);
        rejectAbstractOwner(label, (ClassNode) addition.owner().node());
        List<String> enclosing = binaryNames(addition);
        requireNoSubclass(label, projectClasses, enclosing);
        requireNoInheritedClass(label, projectClasses, enclosing, GroovyShapes.simpleName(type));
        if (addition.base().names().contains(GroovyShapes.simpleName(type))) {
            throw new Rejection(label + " can change the meaning of an existing name");
        }
        if (addition.enclosing().stream().map(TypeModel::node)
                .flatMap(outer -> annotations(head, (ClassNode) outer).stream()).anyMatch(KnownAnnotations::fixesClassOrder)
                || hasProjectAnnotation(projectClasses, enclosing, KnownAnnotations::fixesClassOrder)) {
            throw new Rejection(label + " changes the fixed class order of '" + addition.owner().name() + "'");
        }
    }

    private static List<String> binaryNames(Addition<ModuleNode, ASTNode> addition) {
        return addition.enclosing().stream().map(type -> ((ClassNode) type.node()).getName()).toList();
    }

    private static void rejectAbstractOwner(String label, ClassNode owner) {
        if (owner.isAbstract()) {
            throw new Rejection(label + " can change the meaning of a name in a subclass of '"
                    + GroovyShapes.simpleName(owner) + "'");
        }
    }

    /**
     * Annotations at any depth: a transformation changes the whole class during compilation, and Spock evaluates
     * conditions before the first feature of the specification.
     */
    private void requireInert(String label, ModuleNode head, List<AnnotationNode> annotations) {
        for (AnnotationNode annotation : annotations) {
            String name = resolve(head, annotation.getClassNode().getUnresolvedName());
            if (!KnownAnnotations.isAllowedInside(name)) {
                throw new Rejection(label + " has the annotation '" + name + "', which can affect other tests");
            }
            if (!annotation.getMembers().values().stream().allMatch(GroovyTestSourceVerifier::isInert)) {
                throw new Rejection(label + " has the annotation '" + name + "', which contains code");
            }
        }
    }

    /** Nested annotations are checked on their own. */
    private static boolean isInert(Expression value) {
        return switch (value) {
            case ConstantExpression constant -> true;
            case ClassExpression type -> true;
            case VariableExpression name -> true;
            case PropertyExpression constant -> isInert(constant.getObjectExpression()) && isInert(constant.getProperty());
            case ListExpression list -> list.getExpressions().stream().allMatch(GroovyTestSourceVerifier::isInert);
            case UnaryMinusExpression negative -> isInert(negative.getExpression());
            case BinaryExpression sum when sum.getOperation().getType() == Types.PLUS ->
                    isInert(sum.getLeftExpression()) && isInert(sum.getRightExpression());
            default -> false;
        };
    }

    /** Rejects what could run before the tests of the new class: inherited annotations and static state. */
    private void checkContents(String label, ModuleNode head, ClassNode type) {
        ClassNode supertype = type.getUnresolvedSuperClass(false);
        boolean inherits = supertype != null && !supertype.getUnresolvedName().equals("java.lang.Object")
                || type.getUnresolvedInterfaces(false).length > 0;
        if (inherits && annotations(head, type).contains(KnownAnnotations.NESTED)) {
            throw new Rejection(label + " could inherit annotations from a supertype of '"
                    + GroovyShapes.simpleName(type) + "'");
        }
        for (ASTNode member : GroovyShapes.members(type)) {
            FieldNode field = member instanceof PropertyNode property ? property.getField()
                    : member instanceof FieldNode plain ? plain : null;
            boolean initializes = member instanceof MethodNode method && method.isStaticConstructor()
                    || field != null && field.isStatic() && !field.isEnum()
                    && field.getInitialExpression() != null && !WhereBlock.isLiteral(field.getInitialExpression());
            if (initializes) {
                throw new Rejection(label + " initializes static state in '" + GroovyShapes.simpleName(type) + "'");
            }
            if (member instanceof ClassNode nested) {
                checkContents(label, head, nested);
            }
        }
    }

    private List<String> annotations(ModuleNode module, AnnotatedNode node) {
        return node.getAnnotations().stream()
                .map(annotation -> resolve(module, annotation.getClassNode().getUnresolvedName())).toList();
    }

    /**
     * Whether Spock certainly treats the class as a specification. Its compiled form says so, also if the base class
     * comes from the project or a library. Without that, only {@code spock.lang.Specification} itself as the superclass is
     * a proof, and an import on demand needs the classes of the project: one in the same package comes first.
     */
    private boolean isSpecification(ModuleNode module, ClassNode type) {
        Optional<Boolean> compiled = projectClasses == null ? Optional.empty()
                : projectClasses.isSpecification(type.getName());
        if (compiled.isPresent()) {
            return compiled.get() && !mentionsSpecMetadata(module, type);
        }
        ClassNode supertype = type.getUnresolvedSuperClass(false);
        return supertype != null && names(module).proves(supertype.getUnresolvedName(), KnownAnnotations.SPECIFICATION);
    }

    /** The annotation proves nothing if it can come from the source instead of from Spock. */
    private boolean mentionsSpecMetadata(ModuleNode module, ClassNode type) {
        Set<String> names = new HashSet<>();
        type(new GroovyShapes(names), type);
        singleImports(module).forEach(it -> names.add(KnownAnnotations.simpleName(it.getClassName())));
        return names.contains("SpecMetadata");
    }

    /** Whether Spock turns a method of a specification into a feature and its {@code where:} block into data. */
    private static boolean isFeature(MethodNode method) {
        return (method.getModifiers() & ~(Modifier.PUBLIC | Modifier.FINAL)) == 0
                && WhereBlock.of(statements(method)).body().stream().map(Statement::getStatementLabels)
                .anyMatch(labels -> labels != null && (labels.contains("expect") || labels.contains("then")));
    }

    private NameResolution names(ModuleNode module) {
        Map<String, String> imports = new HashMap<>();
        singleImports(module).forEach(it -> imports.putIfAbsent(it.getAlias(), text(it)));
        Set<String> declared = module.getClasses().stream().map(GroovyShapes::simpleName).collect(Collectors.toSet());
        return new NameResolution(projectClasses, withoutDot(module.getPackageName()), imports, declared,
                module.getStarImports().stream().map(it -> withoutDot(it.getPackageName())).toList(),
                module.getStaticStarImports().values().stream().map(ImportNode::getClassName).toList(),
                !module.getModuleStarImports().isEmpty(), true);
    }

    private static String withoutDot(String packageName) {
        return packageName == null ? "" : packageName.replaceAll("[.]$", "");
    }

    private String resolve(ModuleNode module, String name) {
        return names(module).resolve(name);
    }
}
