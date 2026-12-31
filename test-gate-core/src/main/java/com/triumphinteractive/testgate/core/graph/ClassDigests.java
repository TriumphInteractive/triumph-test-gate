package com.triumphinteractive.testgate.core.graph;

import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.regex.Pattern;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.ModuleNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeAnnotationNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Digests of one class without line numbers, local variable names, and source file names.
 *
 * <p>A body digest contains the digests of the synthetic methods of the same class that the body refers to, instead of
 * their names. Compilers number lambda methods through the whole class: with the name in the digest, a new lambda
 * would change every method after it; without any trace of the target, two lambdas could trade their numbers unnoticed.
 * Closures and anonymous classes are classes of their own with their own digests; there the name stays in the body of
 * the creator. {@link GroovyTables} covers what Groovy numbers through the class.
 */
final class ClassDigests {

    /** Precompiled pages: modification time and digest of the template. Changes of a page start at its file. */
    private static final Set<String> TEMPLATE_FIELDS = Set.of("LAST_MODIFIED", "SOURCE_CHECKSUM");
    private static final Set<String> PAGE_SUPERCLASSES = Set.of("org/grails/gsp/GroovyPage",
            "org/grails/gsp/CompileStaticGroovyPage", "org/grails/gsp/ModelRecordingGroovyPage");

    /**
     * Private methods that something can call without their name in the code of the project: serialization, the launcher
     * of Java, the lifecycle of beans and domain classes, and Groovy, which finds private methods too, for a property, a
     * missing member, a condition, or an operator. Other calls by a name are in {@link DependencyGraph#calledNames}.
     */
    private static final Pattern CALLED_BY_NAME = Pattern.compile("(set|before|after|on)[^a-z].*|getAt|getProperty|isCase|get|set|main"
            + "|init|destroy|close|configure|call|doCall|(property|method)Missing|invokeMethod"
            + "|readObject|readObjectNoData|writeObject|readResolve|writeReplace|readExternal|writeExternal"
            + "|equals|compareTo|compare|hashCode|toString|clone|finalize|as[^a-z].*|to[^a-z].*|iterator|size|length"
            + "|plus|minus|multiply|div|intdiv|mod|remainder|power|next|previous|positive|negative|bitwiseNegate"
            + "|and|or|xor|implies|leftShift|rightShift|rightShiftUnsigned|contains|containsKey|putAt|.*[$<].*");

    /** A property has these only without a parameter. */
    private static final Pattern GETTER = Pattern.compile("(get|is)[^a-z].*");

    private final ClassNode node;
    private final Map<String, MethodNode> syntheticMethods = new HashMap<>();
    private final Map<String, String> bodies = new HashMap<>();
    private final Set<String> inProgress = new HashSet<>();
    private final boolean page;
    /** Internal names of the types that the annotations have as values. Groovy puts the class of a closure there. */
    private final Set<String> annotationValues = new HashSet<>();
    private final GroovyTables tables;

    ClassDigests(ClassNode node) {
        this.node = node;
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) != 0 && hasBody(method)) {
                syntheticMethods.put(method.name + method.desc, method);
            }
        }
        this.page = isPage(node);
        this.tables = new GroovyTables(node);
    }

    /** Complete after {@link #shape} and {@link #members}. */
    Set<String> annotationValues() {
        return Set.copyOf(annotationValues);
    }

    SortedMap<String, String> methods() {
        SortedMap<String, String> result = new TreeMap<>();
        for (MethodNode method : node.methods) {
            if (hasBody(method)) {
                result.put(method.name + method.desc, body(method));
            }
        }
        return result;
    }

    String shape(int classAccess) {
        Text text = new Text();
        text.add(node.version, classAccess, node.name, node.signature, node.superName).list(node.interfaces);
        text.add(node.outerClass, node.outerMethod, node.outerMethodDesc).list(node.permittedSubclasses);
        annotations(text, node.visibleAnnotations, node.invisibleAnnotations,
                node.visibleTypeAnnotations, node.invisibleTypeAnnotations);
        // The attribute also lists classes that only the bodies mention, and its order depends on the bodies.
        for (InnerClassNode inner : node.innerClasses.stream()
                .sorted(Comparator.comparing((InnerClassNode item) -> item.name)).toList()) {
            boolean member = node.name.equals(inner.outerName) && (inner.access & Opcodes.ACC_SYNTHETIC) == 0;
            if (inner.name.equals(node.name) || member) {
                text.add("inner", inner.name, inner.outerName, inner.innerName, inner.access);
            }
        }
        if (node.recordComponents != null) {
            node.recordComponents.forEach(component -> {
                text.add("component", component.name, component.descriptor, component.signature);
                annotations(text, component.visibleAnnotations, component.invisibleAnnotations,
                        component.visibleTypeAnnotations, component.invisibleTypeAnnotations);
            });
        }
        if (node.attrs != null) {
            node.attrs.forEach(attribute -> text.add("attribute", attribute.type));
        }
        if (node.module != null) {
            module(text, node.module);
        }
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_SYNTHETIC) == 0) {
                text.add("field", field.access, field.name, field.desc, field.signature);
                if (page && TEMPLATE_FIELDS.contains(field.name)) {
                    text.add("template");
                } else {
                    constant(text, field.value);
                }
                annotations(text, field.visibleAnnotations, field.invisibleAnnotations,
                        field.visibleTypeAnnotations, field.invisibleTypeAnnotations);
            }
        }
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) == 0 && !tables.isLiteralInitializer(method)
                    && !isHelper(method)) {
                methodShape(text, method);
            }
        }
        return text.digest();
    }

    /** What reflection shows of the fields and methods. No bodies: a changed one alone does not change this digest. */
    String members() {
        Text text = new Text();
        for (FieldNode field : node.fields) {
            if (page && (field.access & Opcodes.ACC_SYNTHETIC) != 0) {
                // The literals of the generated fields, such as the time of the build, are among them.
                continue;
            }
            text.add("field", field.access, field.name, field.desc, field.signature);
            annotations(text, field.visibleAnnotations, field.invisibleAnnotations, field.visibleTypeAnnotations,
                    field.invisibleTypeAnnotations);
        }
        for (MethodNode method : node.methods) {
            methodShape(text, method);
        }
        return text.digest();
    }

    /**
     * A private method that nothing finds but code that calls it by its name. It belongs to the bodies that call it: no
     * framework can see that it is new, is gone, or has another signature. Whether code of another class calls the name
     * takes both graphs, see {@code Relatives}.
     */
    static boolean isHelper(MethodNode method) {
        return (method.access & Opcodes.ACC_PRIVATE) != 0 && (method.access & Opcodes.ACC_SYNTHETIC) == 0
                && hasBody(method) && !CALLED_BY_NAME.matcher(method.name).matches()
                && !(method.desc.startsWith("()") && GETTER.matcher(method.name).matches())
                && method.visibleAnnotations == null && method.invisibleAnnotations == null
                && method.visibleTypeAnnotations == null && method.invisibleTypeAnnotations == null
                && method.visibleParameterAnnotations == null && method.invisibleParameterAnnotations == null;
    }

    private static boolean hasBody(MethodNode method) {
        return (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0;
    }

    private void methodShape(Text text, MethodNode method) {
        text.add("method", method.access, method.name, method.desc, method.signature).list(method.exceptions);
        annotations(text, method.visibleAnnotations, method.invisibleAnnotations,
                method.visibleTypeAnnotations, method.invisibleTypeAnnotations);
        parameterAnnotations(text, method.visibleAnnotableParameterCount, method.visibleParameterAnnotations);
        parameterAnnotations(text, method.invisibleAnnotableParameterCount, method.invisibleParameterAnnotations);
        if (method.parameters != null) {
            // Present only with javac -parameters. Frameworks bind by these names.
            method.parameters.forEach(parameter -> text.add("parameter", parameter.name, parameter.access));
        }
        text.add("default");
        annotationValue(text, method.annotationDefault);
    }

    private void parameterAnnotations(Text text, int count, List<AnnotationNode>[] parameters) {
        text.add("parameter annotations", count);
        if (parameters != null) {
            for (List<AnnotationNode> annotations : parameters) {
                annotations(text, annotations);
            }
        }
    }

    @SafeVarargs
    private void annotations(Text text, List<? extends AnnotationNode>... groups) {
        for (List<? extends AnnotationNode> group : groups) {
            text.add("annotations", group == null ? 0 : group.size());
            if (group != null) {
                for (AnnotationNode annotation : group) {
                    if (annotation instanceof TypeAnnotationNode type) {
                        text.add(type.typeRef, type.typePath);
                    }
                    annotation(text, annotation);
                }
            }
        }
    }

    private void annotation(Text text, AnnotationNode annotation) {
        text.add("annotation", annotation.desc);
        if (annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                text.add(annotation.values.get(i));
                annotationValue(text, annotation.values.get(i + 1));
            }
        }
        text.add("end");
    }

    private void annotationValue(Text text, Object value) {
        if (value instanceof Type type && type.getSort() == Type.OBJECT) {
            annotationValues.add(type.getInternalName());
        }
        switch (value) {
            case AnnotationNode nested -> annotation(text, nested);
            case List<?> items -> {
                text.add("array", items.size());
                items.forEach(item -> annotationValue(text, item));
            }
            case String[] constant -> text.add("enum").list(Arrays.asList(constant));
            case null, default -> constant(text, value);
        }
    }

    private static void module(Text text, ModuleNode module) {
        text.add("module", module.name, module.access, module.version, module.mainClass);
        text.list(module.packages).list(module.uses);
        if (module.requires != null) {
            module.requires.forEach(item -> text.add("requires", item.module, item.access, item.version));
        }
        if (module.exports != null) {
            module.exports.forEach(item -> text.add("exports", item.packaze, item.access).list(item.modules));
        }
        if (module.opens != null) {
            module.opens.forEach(item -> text.add("opens", item.packaze, item.access).list(item.modules));
        }
        if (module.provides != null) {
            module.provides.forEach(item -> text.add("provides", item.service).list(item.providers));
        }
    }

    private String body(MethodNode method) {
        String key = method.name + method.desc;
        String known = bodies.get(key);
        if (known != null) {
            return known;
        }
        if (tables.contains(key) || tables.isLiteralInitializer(method)) {
            // The recorder sees these methods run, so they need a digest. Their users contain what they hold.
            bodies.put(key, ClassInfo.GENERATED_BODY);
            return ClassInfo.GENERATED_BODY;
        }
        inProgress.add(key);
        Text text = new Text();
        if (isHelper(method)) {
            // The shape does not have it, and the calls do not show its flags or the type arguments of its signature.
            methodShape(text, method);
        }
        Map<AbstractInsnNode, String> callSites = tables.callSites(method);
        if (callSites == null) {
            text.add("all call sites", tables.names());
            callSites = Map.of();
        }
        Set<AbstractInsnNode> templateValues = templateValues(method);
        Map<LabelNode, Integer> labels = referencedLabels(method);
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof LabelNode label) {
                if (labels.containsKey(label)) {
                    text.add("label", labels.get(label));
                }
            } else if (templateValues.contains(instruction)) {
                text.add("template");
            } else if (callSites.containsKey(instruction)) {
                text.add("call site", callSites.get(instruction));
            } else if (instruction.getOpcode() >= 0 && !tables.isLiteralSetup(method, instruction)) {
                instruction(text, instruction, labels);
                annotations(text, instruction.visibleTypeAnnotations, instruction.invisibleTypeAnnotations);
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            text.add("try", labels.get(block.start), labels.get(block.end), labels.get(block.handler), block.type);
        }
        String digest = text.digest();
        inProgress.remove(key);
        bodies.put(key, digest);
        return digest;
    }

    /** Numbers the jump targets by position. Other labels only carry line numbers and variable scopes. */
    private static Map<LabelNode, Integer> referencedLabels(MethodNode method) {
        Set<LabelNode> referenced = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode instruction : method.instructions) {
            switch (instruction) {
                case JumpInsnNode jump -> referenced.add(jump.label);
                case TableSwitchInsnNode table -> {
                    referenced.add(table.dflt);
                    referenced.addAll(table.labels);
                }
                case LookupSwitchInsnNode lookup -> {
                    referenced.add(lookup.dflt);
                    referenced.addAll(lookup.labels);
                }
                default -> { }
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            referenced.addAll(List.of(block.start, block.end, block.handler));
        }
        Map<LabelNode, Integer> numbers = new IdentityHashMap<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof LabelNode label && referenced.contains(label)) {
                numbers.put(label, numbers.size());
            }
        }
        return numbers;
    }

    private void instruction(Text text, AbstractInsnNode instruction, Map<LabelNode, Integer> labels) {
        text.add("op", instruction.getOpcode());
        switch (instruction) {
            case InsnNode plain -> { }
            case IntInsnNode integer -> text.add(integer.operand);
            case VarInsnNode variable -> text.add(variable.var);
            case TypeInsnNode type -> text.add(type.desc);
            case FieldInsnNode field -> {
                List<AbstractInsnNode> literal = field.owner.equals(node.name) ? tables.literal(field.name) : null;
                if (literal == null) {
                    text.add(field.owner, field.name, field.desc);
                    if (field.owner.equals(node.name) && GroovyTables.isLiteral(field.name)) {
                        syntheticMethods.keySet().stream().filter(GroovyTables::isLiteralTable)
                                .forEach(table -> synthetic(text, table));
                    }
                } else {
                    text.add("literal", field.desc);
                    literal.forEach(part -> instruction(text, part, labels));
                }
            }
            case MethodInsnNode method -> {
                target(text, method.owner, method.name, method.desc);
                text.add(method.itf);
            }
            case InvokeDynamicInsnNode dynamic -> {
                text.add(dynamic.name, dynamic.desc);
                constant(text, dynamic.bsm);
                text.add(dynamic.bsmArgs.length);
                for (Object argument : dynamic.bsmArgs) {
                    constant(text, argument);
                }
            }
            case JumpInsnNode jump -> text.add(labels.get(jump.label));
            case LdcInsnNode constant -> constant(text, constant.cst);
            case IincInsnNode increment -> text.add(increment.var, increment.incr);
            case TableSwitchInsnNode table -> {
                text.add(table.min, table.max, labels.get(table.dflt), table.labels.size());
                table.labels.forEach(label -> text.add(labels.get(label)));
            }
            case LookupSwitchInsnNode lookup -> {
                text.add(labels.get(lookup.dflt), lookup.keys.size());
                lookup.keys.forEach(text::item);
                lookup.labels.forEach(label -> text.add(labels.get(label)));
            }
            case MultiANewArrayInsnNode array -> text.add(array.desc, array.dims);
            default -> throw new IllegalStateException("Unknown instruction " + instruction.getClass().getName());
        }
    }

    private void target(Text text, String owner, String name, String descriptor) {
        String key = name + descriptor;
        if (owner.equals(node.name) && syntheticMethods.containsKey(key) && !inProgress.contains(key)) {
            text.add(owner, descriptor);
            synthetic(text, key);
        } else {
            text.add(owner, name, descriptor);
        }
    }

    private void synthetic(Text text, String key) {
        text.add("synthetic", inProgress.contains(key) ? key : body(syntheticMethods.get(key)));
    }

    private void constant(Text text, Object value) {
        switch (value) {
            case null -> text.item(null);
            case Handle handle -> {
                text.add("handle", handle.getTag(), handle.isInterface());
                target(text, handle.getOwner(), handle.getName(), handle.getDesc());
            }
            case ConstantDynamic dynamic -> {
                text.add("condy", dynamic.getName(), dynamic.getDescriptor());
                constant(text, dynamic.getBootstrapMethod());
                text.add(dynamic.getBootstrapMethodArgumentCount());
                for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++) {
                    constant(text, dynamic.getBootstrapMethodArgument(i));
                }
            }
            case Type type -> text.add("type", type.getDescriptor());
            default -> {
                text.add(value.getClass().getSimpleName());
                if (value.getClass().isArray()) {
                    int length = Array.getLength(value);
                    text.add(length);
                    for (int i = 0; i < length; i++) {
                        text.add(Array.get(value, i));
                    }
                } else {
                    text.add(value);
                }
            }
        }
    }

    /** By superclass and generated members: anybody can name a class like a page. */
    private static boolean isPage(ClassNode node) {
        return node.superName != null && PAGE_SUPERCLASSES.contains(node.superName)
                && node.methods.stream().anyMatch(method -> method.name.equals("getGroovyPageFileName")
                        && method.desc.equals("()Ljava/lang/String;"))
                && Stream.of("JSP_TAGS", "CONTENT_TYPE").allMatch(name -> node.fields.stream()
                        .anyMatch(field -> field.name.equals(name) && (field.access & Opcodes.ACC_STATIC) != 0));
    }

    /** The instructions in the static initializer of a page that push the values of its template fields. */
    private Set<AbstractInsnNode> templateValues(MethodNode method) {
        Set<AbstractInsnNode> result = new HashSet<>();
        if (!page || !method.name.equals("<clinit>")) {
            return result;
        }
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTSTATIC
                    && field.owner.equals(node.name) && TEMPLATE_FIELDS.contains(field.name)) {
                AbstractInsnNode value = field.getPrevious();
                while (value != null && isConversion(value)) {
                    value = value.getPrevious();
                }
                if (value instanceof LdcInsnNode
                        || value instanceof FieldInsnNode read && tables.literal(read.name) != null) {
                    result.add(value);
                }
            }
        }
        return result;
    }

    /** Groovy converts even a constant: a call or cast, and the class constant that is the operand of some of them. */
    private static boolean isConversion(AbstractInsnNode instruction) {
        return switch (instruction.getOpcode()) {
            case -1, Opcodes.INVOKEDYNAMIC, Opcodes.INVOKEINTERFACE, Opcodes.INVOKESTATIC, Opcodes.CHECKCAST -> true;
            case Opcodes.LDC -> ((LdcInsnNode) instruction).cst instanceof Type;
            default -> false;
        };
    }

    /** Hashes a sequence of values. Each one carries its length, so that no two sequences give the same bytes. */
    private static final class Text {

        private final MessageDigest digest;

        Text() {
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 is required by the Java platform", e);
            }
        }

        Text add(Object... values) {
            for (Object value : values) {
                item(value);
            }
            return this;
        }

        Text list(List<String> values) {
            item(values == null ? 0 : values.size());
            if (values != null) {
                values.forEach(this::item);
            }
            return this;
        }

        void item(Object value) {
            if (value == null) {
                digest.update((byte) '-');
                return;
            }
            // Raw UTF-16: string constants can contain unpaired surrogates, which encoders replace.
            String string = value.toString();
            ByteBuffer bytes = ByteBuffer.allocate(4 + 2 * string.length()).putInt(string.length());
            for (int i = 0; i < string.length(); i++) {
                bytes.putChar(string.charAt(i));
            }
            digest.update((byte) '+');
            digest.update(bytes.flip());
        }

        String digest() {
            return HexFormat.of().formatHex(digest.digest());
        }
    }
}
