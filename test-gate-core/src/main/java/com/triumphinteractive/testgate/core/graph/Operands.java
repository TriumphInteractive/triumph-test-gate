package com.triumphinteractive.testgate.core.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * What the code of one Groovy method shows about the receiver and the arguments of its calls: a type, and the name of the
 * variable or the property that they are read from. Everything unknown is an {@code Object} without a name.
 */
final class Operands {

    static final String OBJECT = "Ljava/lang/Object;";
    static final String CALL_SITE = "org/codehaus/groovy/runtime/callsite/CallSite";
    /** Groovy puts an argument with a cast into one of these, with the class of the cast. */
    private static final String WRAPPER = "Lorg/codehaus/groovy/runtime/wrappers/Wrapper;";
    private static final Type OBJECTS = Type.getType("[Ljava/lang/Object;");
    private static final int DEPTH = 4;

    /** @param name of the variable, field, or property, or {@code null} */
    record Operand(String type, String name) {

        static final Operand UNKNOWN = new Operand(OBJECT, null);
    }

    private final MethodNode method;
    private final Map<AbstractInsnNode, String> sites;
    private final Map<AbstractInsnNode, Integer> positions = new HashMap<>();
    private final Frame<SourceValue>[] frames;

    /**
     * @param sites the instructions that push the index of a classic call site, with its name
     * @throws AnalyzerException if the code cannot be followed
     */
    Operands(ClassNode node, MethodNode method, Map<AbstractInsnNode, String> sites) throws AnalyzerException {
        this.method = method;
        this.sites = sites;
        for (AbstractInsnNode instruction : method.instructions) {
            positions.put(instruction, positions.size());
        }
        this.frames = new Analyzer<>(new SourceInterpreter()).analyze(node.name, method);
    }

    /**
     * The receiver and the arguments of a call through a classic call site or {@code invokedynamic}.
     *
     * @return the receiver and one array of objects if the code makes the array of the arguments in another way, and
     *         nothing for code that never runs
     */
    List<Operand> of(AbstractInsnNode call) {
        Frame<SourceValue> frame = frames[positions.get(call)];
        if (frame == null) {
            return List.of();
        }
        String descriptor = call instanceof MethodInsnNode site ? site.desc : ((InvokeDynamicInsnNode) call).desc;
        Type[] types = Type.getArgumentTypes(descriptor);
        List<Operand> result = operands(frame, types);
        if (call instanceof MethodInsnNode && types[types.length - 1].equals(OBJECTS)) {
            result.removeLast();
            Set<AbstractInsnNode> arrays = frame.getStack(frame.getStackSize() - 1).insns;
            if (arrays.size() == 1 && arrays.iterator().next() instanceof MethodInsnNode array
                    && array.owner.endsWith("/ArrayUtil") && frames[positions.get(array)] != null) {
                result.addAll(operands(frames[positions.get(array)], Type.getArgumentTypes(array.desc)));
            } else {
                result.add(new Operand(OBJECTS.getDescriptor(), null));
            }
        }
        return result;
    }

    /** @param name the text with the name of the method that is called */
    record CallByName(LdcInsnNode name, List<Operand> operands) {
    }

    /**
     * A call to which the compiler of Groovy or Spock passes the name of the method, with its receiver and one operand
     * for each argument.
     *
     * @param call has the receiver, the name, and, if there are any, an array of the arguments next to each other
     * @return null if the code has another form
     */
    CallByName byName(MethodInsnNode call) {
        Frame<SourceValue> frame = frames[positions.get(call)];
        List<Type> types = List.of(Type.getArgumentTypes(call.desc));
        int array = types.contains(OBJECTS) ? types.indexOf(OBJECTS) : types.size();
        if (frame == null || array < 2) {
            return null;
        }
        int first = frame.getStackSize() - types.size();
        if (!(recorded(frame.getStack(first + array - 1), true) instanceof LdcInsnNode name)
                || !(name.cst instanceof String)) {
            return null;
        }
        int size = array == types.size() ? 0 : -1;
        if (size < 0 && recorded(frame.getStack(first + array), false) instanceof TypeInsnNode made
                && made.getOpcode() == Opcodes.ANEWARRAY && made.getPrevious() != null) {
            size = made.getPrevious().getOpcode() - Opcodes.ICONST_0;
        }
        if (size < 0 || size > 5) {
            return null;
        }
        AbstractInsnNode receiver = recorded(frame.getStack(first + array - 2), false);
        List<Operand> operands = new ArrayList<>();
        operands.add(receiver == null ? Operand.UNKNOWN : operand(receiver, DEPTH));
        for (int i = 0; i < size; i++) {
            operands.add(Operand.UNKNOWN);
        }
        return new CallByName(name, operands);
    }

    /** The texts among the arguments of a call that also gets the type itself, or nothing if it does not. */
    List<LdcInsnNode> textsWithType(AbstractInsnNode call, String type) {
        Frame<SourceValue> frame = frames[positions.get(call)];
        if (frame == null) {
            return List.of();
        }
        int count = Type.getArgumentCount(call instanceof MethodInsnNode method ? method.desc
                : ((InvokeDynamicInsnNode) call).desc);
        boolean typed = false;
        List<LdcInsnNode> texts = new ArrayList<>();
        for (int i = frame.getStackSize() - count; i < frame.getStackSize(); i++) {
            if (recorded(frame.getStack(i), false) instanceof LdcInsnNode constant) {
                typed |= constant.cst instanceof Type of && of.getInternalName().equals(type);
                if (constant.cst instanceof String) {
                    texts.add(constant);
                }
            }
        }
        return typed ? texts : List.of();
    }

    /** Where a value comes from that Spock keeps for its message, or null if there are several places. */
    private AbstractInsnNode recorded(SourceValue value, boolean text) {
        while (value.insns.size() == 1) {
            AbstractInsnNode source = value.insns.iterator().next();
            Frame<SourceValue> frame = frames[positions.get(source)];
            boolean passedOn = source instanceof MethodInsnNode call
                    && (call.owner.equals("org/spockframework/runtime/ValueRecorder") && call.name.equals("record")
                            || text && call.name.equals("castToString"))
                    || text && (source.getOpcode() == Opcodes.CHECKCAST
                            || source instanceof InvokeDynamicInsnNode cast && cast.name.equals("cast"))
                    || source.getOpcode() == Opcodes.DUP;
            if (!passedOn || frame == null) {
                return source;
            }
            value = frame.getStack(frame.getStackSize() - 1);
        }
        return null;
    }

    private List<Operand> operands(Frame<SourceValue> frame, Type[] types) {
        List<Operand> result = new ArrayList<>();
        int first = frame.getStackSize() - types.length;
        for (int i = 0; i < types.length; i++) {
            Operand found = operand(frame.getStack(first + i), DEPTH);
            String declared = types[i].getDescriptor();
            result.add(declared.equals(OBJECT) || declared.equals(WRAPPER) ? found : new Operand(declared, found.name));
        }
        return result;
    }

    /** A value that comes from several places is known only as far as they agree. */
    private Operand operand(SourceValue value, int depth) {
        Set<String> types = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (AbstractInsnNode source : value.insns) {
            Operand operand = depth == 0 ? Operand.UNKNOWN : operand(source, depth);
            types.add(operand.type);
            names.add(operand.name);
        }
        return new Operand(types.size() == 1 ? types.iterator().next() : OBJECT,
                names.size() == 1 ? names.iterator().next() : null);
    }

    private Operand operand(AbstractInsnNode source, int depth) {
        return switch (source) {
            case LdcInsnNode constant when constant.cst instanceof String -> new Operand("Ljava/lang/String;", null);
            case TypeInsnNode made when made.getOpcode() == Opcodes.NEW || made.getOpcode() == Opcodes.CHECKCAST ->
                    ofType(Type.getObjectType(made.desc));
            case VarInsnNode variable when variable.getOpcode() == Opcodes.ALOAD -> variable(variable);
            case FieldInsnNode field when field.getOpcode() == Opcodes.GETFIELD
                    || field.getOpcode() == Opcodes.GETSTATIC -> new Operand(field.desc, field.name);
            case InvokeDynamicInsnNode dynamic when dynamic.name.equals("init") -> created(dynamic, dynamic.desc);
            case InvokeDynamicInsnNode dynamic -> new Operand(objectType(dynamic.desc),
                    dynamic.name.equals("getProperty") && dynamic.bsmArgs.length > 0
                            && dynamic.bsmArgs[0] instanceof String property ? property : null);
            case MethodInsnNode call -> result(call, depth);
            // The compiler copies a new object for its constructor.
            case InsnNode copy when copy.getOpcode() == Opcodes.DUP && frames[positions.get(copy)] != null -> {
                Frame<SourceValue> frame = frames[positions.get(copy)];
                yield operand(frame.getStack(frame.getStackSize() - 1), depth - 1);
            }
            default -> Operand.UNKNOWN;
        };
    }

    private Operand result(MethodInsnNode call, int depth) {
        Frame<SourceValue> frame = frames[positions.get(call)];
        String type = objectType(call.desc);
        if (type.equals(WRAPPER)) {
            Set<AbstractInsnNode> casts = frame == null ? Set.of() : frame.getStack(frame.getStackSize() - 1).insns;
            return new Operand(casts.size() == 1 && casts.iterator().next() instanceof LdcInsnNode cast
                    && cast.cst instanceof Type to ? to.getDescriptor() : OBJECT, null);
        }
        if (frame == null || Type.getArgumentCount(call.desc) >= frame.getStackSize()) {
            return new Operand(type, null);
        }
        if (call.owner.equals(CALL_SITE) && call.name.equals("callConstructor")) {
            return created(call, call.desc);
        }
        SourceValue owner = frame.getStack(frame.getStackSize() - 1 - Type.getArgumentCount(call.desc));
        // A variable that a closure shares with the code around it.
        if (call.owner.equals("groovy/lang/Reference") && call.name.equals("get")) {
            return new Operand(OBJECT, operand(owner, depth - 1).name);
        }
        if (call.owner.equals(CALL_SITE) && call.name.contains("GetProperty") && owner.insns.size() == 1) {
            // The element of the array of call sites, behind the push of its index.
            return new Operand(OBJECT, sites.get(owner.insns.iterator().next().getPrevious()));
        }
        return new Operand(type, null);
    }

    /** The new object of a dynamic call of a constructor, whose first argument is the class. */
    private Operand created(AbstractInsnNode call, String descriptor) {
        Frame<SourceValue> frame = frames[positions.get(call)];
        Set<AbstractInsnNode> types = frame == null ? Set.of()
                : frame.getStack(frame.getStackSize() - Type.getArgumentCount(descriptor)).insns;
        return types.size() == 1 && types.iterator().next() instanceof LdcInsnNode constant
                && constant.cst instanceof Type type ? ofType(type) : Operand.UNKNOWN;
    }

    private static Operand ofType(Type type) {
        // A text with values in it.
        return new Operand(type.getInternalName().equals("org/codehaus/groovy/runtime/GStringImpl")
                ? "Lgroovy/lang/GString;" : type.getDescriptor(), null);
    }

    private static String objectType(String descriptor) {
        String type = Type.getReturnType(descriptor).getDescriptor();
        return type.length() == 1 ? OBJECT : type;
    }

    /** With the declared type, as far as the class file has the table of the variables. */
    private Operand variable(VarInsnNode variable) {
        int position = positions.get(variable);
        if (method.localVariables != null) {
            for (LocalVariableNode local : method.localVariables) {
                if (local.index == variable.var && positions.get(local.start) <= position
                        && position < positions.get(local.end)) {
                    return new Operand(local.desc, local.name);
                }
            }
        }
        return new Operand(parameterType(variable.var), null);
    }

    /** Without the table: the type of a parameter, if nothing else is ever stored in its place. */
    private String parameterType(int index) {
        int next = (method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        for (Type type : Type.getArgumentTypes(method.desc)) {
            if (next == index && type.getSort() >= Type.ARRAY && positions.keySet().stream().noneMatch(
                    other -> other instanceof VarInsnNode store && store.getOpcode() == Opcodes.ASTORE
                            && store.var == index)) {
                return type.getDescriptor();
            }
            next += type.getSize();
        }
        return OBJECT;
    }
}
