package com.triumphinteractive.testgate.core.verify;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.AnnotationNode;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.ConstructorNode;
import org.codehaus.groovy.ast.EnumConstantClassNode;
import org.codehaus.groovy.ast.FieldNode;
import org.codehaus.groovy.ast.GenericsType;
import org.codehaus.groovy.ast.ImportNode;
import org.codehaus.groovy.ast.InnerClassNode;
import org.codehaus.groovy.ast.IntersectionTypeClassNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.PackageNode;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.PropertyNode;
import org.codehaus.groovy.ast.RecordComponentNode;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.*;
import org.codehaus.groovy.ast.stmt.*;
import org.codehaus.groovy.syntax.Token;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Writes Groovy syntax trees as shapes. Groovy has no meta model, so all fields of a node are read by reflection, except
 * those listed as irrelevant: a field that a new parser version adds is compared without a change here. Node classes
 * and value types that are not listed end the verification.
 */
final class GroovyShapes {

    static final Set<Class<?>> NODE_TYPES = Set.of(
            AnnotationNode.class, ConstructorNode.class, FieldNode.class, GenericsType.class, ImportNode.class,
            MethodNode.class, PackageNode.class, Parameter.class, PropertyNode.class, RecordComponentNode.class,
            AnnotationConstantExpression.class, ArgumentListExpression.class, ArrayExpression.class,
            AttributeExpression.class, BinaryExpression.class, BitwiseNegationExpression.class, BooleanExpression.class,
            CastExpression.class, ClassExpression.class, ClosureExpression.class, ClosureListExpression.class,
            ConstantExpression.class, ConstructorCallExpression.class, DeclarationExpression.class,
            ElvisOperatorExpression.class, EmptyExpression.class, GStringExpression.class, LambdaExpression.class,
            ListExpression.class, MapEntryExpression.class, MapExpression.class, MethodCallExpression.class,
            MethodPointerExpression.class, MethodReferenceExpression.class, NamedArgumentListExpression.class,
            NotExpression.class, PostfixExpression.class, PrefixExpression.class, PropertyExpression.class,
            RangeExpression.class, SpreadExpression.class, SpreadMapExpression.class, StaticMethodCallExpression.class,
            SwitchExpression.class, TernaryExpression.class, TupleExpression.class, UnaryMinusExpression.class,
            UnaryPlusExpression.class, VariableExpression.class,
            AssertStatement.class, BlockStatement.class, BreakStatement.class, CaseStatement.class, CatchStatement.class,
            ContinueStatement.class, DoWhileStatement.class, EmptyStatement.class, ExpressionStatement.class,
            ForStatement.class, IfStatement.class, ReturnStatement.class, SwitchStatement.class,
            SynchronizedStatement.class, ThrowStatement.class, TryCatchStatement.class, WhileStatement.class,
            YieldStatement.class);

    /** Positions, links back to the parent, caches, and results of later compiler phases. */
    static final Set<String> IRRELEVANT_FIELDS = Set.of(
            "ASTNode.lineNumber", "ASTNode.columnNumber", "ASTNode.lastLineNumber", "ASTNode.lastColumnNumber",
            "ASTNode.metaDataMap",
            "AnnotatedNode.declaringClass",
            "FieldNode.owner",
            "ImportNode.hashCode",
            "MethodNode.typeDescriptor",
            "VariableExpression.accessedVariable");

    /** Fields of a class node that {@link #appendTypeReference} and {@link #typeHeader} cover or deliberately skip. */
    static final Set<String> KNOWN_CLASS_NODE_FIELDS = Set.of(
            "name", "modifiers", "mixins", "objectInitializers", "constructors", "methods", "methodsList", "fields",
            "properties", "fieldIndex", "superClass", "interfaces", "isPrimaryNode", "permittedSubclasses",
            "recordComponents", "lazyInitLock", "lazyInitDone", "clazz", "componentType", "outerClassType", "redirect",
            "innerClasses", "enclosingMethod", "genericsTypes", "placeholder", "usesGenerics", "script", "scriptBody",
            "staticClass", "syntheticPublic", "annotated", "typeAnnotations", "transformInstances");

    /** Metadata that repeats another part of the tree. */
    private static final Set<String> REDUNDANT_METADATA = Set.of(
            "_ANONYMOUS_INNER_CLASS_SUPER_CLASS", "_CLASS_DECLARATION_CLASS_NODE", "_CLASS_NAME",
            "_CMD_EXPRESSION_BASE_EXPR", "_PATH_EXPRESSION_BASE_EXPR", "_VARIABLE_DECLARATION_VARIABLE_TYPE",
            ModuleNode.class.toString());

    private static final Map<Class<?>, List<Field>> FIELDS = new ConcurrentHashMap<>();

    private final Set<String> names;
    private final Set<ClassNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Object> path = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<AnnotationNode> annotations = new ArrayList<>();
    private boolean dynamicCalls;

    GroovyShapes(Set<String> names) {
        this.names = names;
    }

    /** Class nodes whose declaration was written. */
    Set<ClassNode> visited() {
        return visited;
    }

    /** All annotations written so far, at any depth. */
    List<AnnotationNode> annotations() {
        return annotations;
    }

    boolean dynamicCalls() {
        return dynamicCalls;
    }

    String shape(Object value) {
        ShapeBuilder shape = new ShapeBuilder();
        append(shape, value);
        return shape.toString();
    }

    /** Everything of a method except its code. */
    String methodHeader(MethodNode method) {
        ShapeBuilder shape = new ShapeBuilder();
        appendNode(shape, method, "MethodNode.code");
        return shape.toString();
    }

    String typeHeader(ClassNode type) {
        ShapeBuilder shape = new ShapeBuilder();
        appendTypeHeader(shape, type);
        return shape.toString();
    }

    static boolean isAnonymous(ClassNode type) {
        return type instanceof EnumConstantClassNode || type instanceof InnerClassNode inner && inner.isAnonymous();
    }

    private void append(ShapeBuilder shape, Object value) {
        switch (value) {
            case null -> shape.absent();
            case ClassNode type when isAnonymous(type) -> appendAnonymousType(shape, type);
            case ClassNode type -> appendTypeReference(shape, type);
            case ASTNode node -> appendNode(shape, node, "");
            case Token token -> shape.open("token").value(token.getType()).value(token.getText()).close();
            case groovyjarjarantlr4.v4.runtime.Token token ->
                    shape.open("token").value(token.getType()).value(token.getText()).close();
            case Object[] array -> appendAll(shape, List.of(array));
            case Collection<?> collection -> appendAll(shape, collection);
            case Map<?, ?> map -> {
                shape.open("map");
                map.forEach((key, item) -> {
                    append(shape, key);
                    append(shape, item);
                });
                shape.close();
            }
            case String string -> {
                CapturableNames.addLiteral(names, string);
                shape.value(string);
            }
            case Number number -> shape.value(number);
            case Boolean flag -> shape.value(flag);
            case Character character -> shape.value(character);
            case Enum<?> constant -> shape.value(constant.name());
            default -> throw new Rejection("unknown syntax: " + value.getClass().getName());
        }
    }

    private void appendAll(ShapeBuilder shape, Collection<?> values) {
        shape.open("list");
        values.forEach(value -> append(shape, value));
        shape.close();
    }

    private void appendNode(ShapeBuilder shape, ASTNode node, String without) {
        // The shared instances of empty nodes are anonymous subclasses.
        Class<?> kind = node.getClass().isAnonymousClass() ? node.getClass().getSuperclass() : node.getClass();
        if (!NODE_TYPES.contains(kind)) {
            throw new Rejection("unknown syntax: " + node.getClass().getName());
        }
        if (node instanceof MethodCallExpression call && !(call.getMethod() instanceof ConstantExpression)
                || node instanceof MethodPointerExpression pointer
                && !(pointer.getMethodName() instanceof ConstantExpression)) {
            dynamicCalls = true;
        }
        if (node instanceof AnnotationNode annotation) {
            annotations.add(annotation);
        }
        if (!path.add(node)) {
            throw new Rejection("syntax tree has a cycle at " + node.getClass().getSimpleName());
        }
        shape.open(kind.getSimpleName());
        for (Field field : fields(node.getClass())) {
            String name = field.getDeclaringClass().getSimpleName() + "." + field.getName();
            if (!name.equals(without)) {
                shape.property(field.getName());
                append(shape, read(field, node));
            }
        }
        appendMetadata(shape, node);
        shape.close();
        path.remove(node);
    }

    private void appendMetadata(ShapeBuilder shape, ASTNode node) {
        Map<String, Object> metadata = new TreeMap<>();
        node.getNodeMetaData().forEach((key, value) -> metadata.put(key.toString(), value));
        metadata.forEach((key, value) -> {
            shape.property(key);
            if (!REDUNDANT_METADATA.contains(key)) {
                append(shape, value);
            }
        });
    }

    private void appendTypeReference(ShapeBuilder shape, ClassNode type) {
        String name = type.getUnresolvedName();
        Collections.addAll(names, name.split("[.$]"));
        shape.open("type").value(name).value(type.isGenericsPlaceHolder());
        if (path.add(type)) {
            append(shape, type.getComponentType());
            append(shape, type.getGenericsTypes());
            append(shape, type.getTypeAnnotations());
            if (!type.isPrimaryClassNode()) {
                append(shape, type.getAnnotations());
            }
            if (type instanceof IntersectionTypeClassNode intersection) {
                for (ClassNode component : intersection.getInterfaces()) {
                    append(shape, component);
                }
                append(shape, intersection.getUnresolvedSuperClass(false));
            }
            path.remove(type);
        }
        shape.close();
    }

    private void appendTypeHeader(ShapeBuilder shape, ClassNode type) {
        visited.add(type);
        shape.open(type.getClass().getSimpleName())
                .property("name").value(isAnonymous(type) ? "" : type.getName())
                .property("modifiers").value(type.getModifiers())
                .property("staticClass").value(type.isStaticClass())
                .property("syntheticPublic").value(type.isSyntheticPublic())
                .property("script").value(type.isScript());
        if (!isAnonymous(type)) {
            names.add(simpleName(type));
        }
        append(shape, type.getAnnotations());
        append(shape, type.getTypeAnnotations());
        append(shape, type.getGenericsTypes());
        append(shape, type.getUnresolvedSuperClass(false));
        append(shape, type.getUnresolvedInterfaces(false));
        append(shape, type.getPermittedSubclasses());
        append(shape, type.getRecordComponents());
        append(shape, type.getMixins());
        appendMetadata(shape, type);
        shape.close();
    }

    private void appendAnonymousType(ShapeBuilder shape, ClassNode type) {
        if (!path.add(type)) {
            shape.value("enclosing type");
            return;
        }
        shape.open("anonymous");
        appendTypeHeader(shape, type);
        for (ASTNode member : members(type)) {
            if (member instanceof ClassNode nested) {
                throw new Rejection("anonymous class declares the type '" + simpleName(nested) + "'");
            }
            append(shape, member);
        }
        shape.close();
        path.remove(type);
    }

    static String simpleName(ClassNode type) {
        return type.getName().substring(Math.max(type.getName().lastIndexOf('.'), type.getName().lastIndexOf('$')) + 1);
    }

    /** Members in source order: properties, other fields, methods, constructors, initializers, and named types. */
    static List<ASTNode> members(ClassNode type) {
        List<ASTNode> members = new ArrayList<>(type.getProperties());
        Set<FieldNode> backing = Collections.newSetFromMap(new IdentityHashMap<>());
        type.getProperties().forEach(property -> backing.add(property.getField()));
        type.getFields().stream().filter(field -> !backing.contains(field)).forEach(members::add);
        members.addAll(type.getDeclaredConstructors());
        members.addAll(type.getMethods());
        members.addAll(type.getObjectInitializerStatements());
        type.getInnerClasses().forEachRemaining(inner -> {
            if (!isAnonymous(inner)) {
                members.add(inner);
            }
        });
        members.sort((left, right) -> left.getLineNumber() != right.getLineNumber()
                ? Integer.compare(left.getLineNumber(), right.getLineNumber())
                : Integer.compare(left.getColumnNumber(), right.getColumnNumber()));
        return members;
    }

    private static List<Field> fields(Class<?> type) {
        return FIELDS.computeIfAbsent(type, GroovyShapes::readFields);
    }

    static List<Field> readFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() != VariableScope.class
                        && !IRRELEVANT_FIELDS.contains(current.getSimpleName() + "." + field.getName())) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
        }
        return List.copyOf(fields);
    }

    private static Object read(Field field, Object node) {
        try {
            return field.get(node);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

}
