package com.triumphinteractive.testgate.runtime;

import java.util.ArrayList;
import java.util.List;

import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The members and instructions that the JaCoCo agent adds to a class, literally as it writes them on Java 9 and later.
 * Anything that only resembles them is not recognized, even if it looks harmless.
 */
final class JacocoProbes {

    static final String INIT = "$jacocoInit";
    static final String DATA = "$jacocoData";

    private static final String ARRAY = "[Z";
    private static final String DYNAMIC_INIT =
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;)[Z";
    private static final int INIT_ACCESS = Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC;
    /** In an expected sequence: any instruction that pushes the number of probes. */
    private static final String COUNT = "count";

    /** The number of probes of the class. */
    private final int count;
    /** What precedes the store of the probes in their variable, at the start of each method. */
    private final List<String> setup;
    private final List<String> initializerSetup;

    private JacocoProbes(int count, List<String> setup, List<String> initializerSetup) {
        this.count = count;
        this.setup = setup;
        this.initializerSetup = initializerSetup;
    }

    static boolean areIn(ClassNode type) {
        return type.methods.stream().anyMatch(method -> method.name.equals(INIT))
                || type.fields.stream().anyMatch(field -> field.name.equals(DATA));
    }

    /**
     * @param addedInitializer whether the static initializer is not from the class file
     * @return null if the members are not exactly those of JaCoCo
     */
    static JacocoProbes of(ClassNode type, boolean addedInitializer) {
        List<MethodNode> inits = type.methods.stream().filter(method -> method.name.equals(INIT)).toList();
        List<FieldNode> fields = type.fields.stream().filter(field -> field.name.equals(DATA)).toList();
        if (inits.size() != 1 || inits.getFirst().access != INIT_ACCESS) {
            return null;
        }
        MethodNode init = inits.getFirst();
        boolean isInterface = (type.access & Opcodes.ACC_INTERFACE) != 0;
        int count = countIn(init);
        List<String> access = access(type.name);
        String putData = Opcodes.PUTSTATIC + " " + type.name + "." + DATA + " " + ARRAY;
        if (init.desc.equals(DYNAMIC_INIT)) {
            List<String> setup = List.of(constant(new ConstantDynamic(DATA, "Ljava/lang/Object;",
                    new Handle(Opcodes.H_INVOKESTATIC, type.name, INIT, DYNAMIC_INIT, isInterface))),
                    Opcodes.CHECKCAST + " " + ARRAY);
            return fields.isEmpty() && !addedInitializer
                    && isExactly(init, join(access, List.of(text(Opcodes.ARETURN))), count)
                            ? new JacocoProbes(count, setup, setup) : null;
        }
        List<String> initCode = join(
                List.of(Opcodes.GETSTATIC + " " + type.name + "." + DATA + " " + ARRAY, text(Opcodes.DUP),
                        text(Opcodes.IFNONNULL), text(Opcodes.POP)),
                access, isInterface ? List.of() : List.of(text(Opcodes.DUP), putData), List.of(text(Opcodes.ARETURN)));
        int fieldAccess = Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC | (isInterface
                ? Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL : Opcodes.ACC_PRIVATE | Opcodes.ACC_TRANSIENT);
        if (!init.desc.equals("()" + ARRAY) || fields.size() != 1 || !fields.getFirst().desc.equals(ARRAY)
                || fields.getFirst().access != fieldAccess || !isExactly(init, initCode, count)) {
            return null;
        }
        List<AbstractInsnNode> code = code(init);
        if (next(((JumpInsnNode) code.get(2)).label) != code.getLast()) {
            return null;
        }
        if (addedInitializer) {
            MethodNode initializer = type.methods.stream().filter(method -> method.name.equals("<clinit>")).findFirst()
                    .orElse(null);
            if (initializer == null || initializer.access != (Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC)
                    || !isExactly(initializer, join(access, List.of(putData, text(Opcodes.RETURN))), count)) {
                return null;
            }
        }
        List<String> setup = List.of(Opcodes.INVOKESTATIC + " " + type.name + "." + INIT + "()" + ARRAY + isInterface);
        return new JacocoProbes(count, setup,
                isInterface ? join(access, List.of(text(Opcodes.DUP), putData)) : setup);
    }

    /**
     * An interface whose only code is its static initializer gets no members: the initializer asks the agent itself.
     *
     * @return null if this is no such interface with probes
     */
    static JacocoProbes withoutMembers(ClassNode type) {
        List<MethodNode> methods = type.methods.stream().filter(method -> method.instructions.size() > 0).toList();
        if ((type.access & Opcodes.ACC_INTERFACE) == 0 || methods.size() != 1
                || !methods.getFirst().name.equals("<clinit>")) {
            return null;
        }
        List<String> access = access(type.name);
        List<AbstractInsnNode> code = code(methods.getFirst());
        int count = countIn(methods.getFirst());
        return code.size() > access.size() && matches(code.subList(0, access.size()), access, count)
                ? new JacocoProbes(count, access, access) : null;
    }

    /**
     * The instruction at the start of a method that stores the probes in their variable, or null.
     *
     * @param first the first variable that is no parameter
     */
    VarInsnNode store(MethodNode method, int first) {
        List<String> expected = method.name.equals("<clinit>") ? initializerSetup : setup;
        List<AbstractInsnNode> code = code(method);
        // Some versions leave one variable before that of the probes free.
        return code.size() > expected.size() && matches(code.subList(0, expected.size()), expected, count)
                && code.get(expected.size()) instanceof VarInsnNode store && store.getOpcode() == Opcodes.ASTORE
                && (store.var == first || store.var == first + 1) ? store : null;
    }

    /** The instruction after {@code probes[number] = true}, or null if there is no such probe here. */
    AbstractInsnNode after(AbstractInsnNode node, int variable) {
        if (node.getOpcode() != Opcodes.ALOAD || ((VarInsnNode) node).var != variable) {
            return null;
        }
        AbstractInsnNode number = node.getNext();
        Integer index = number == null ? null : pushed(number);
        // Any other number would throw.
        if (index == null || index < 0 || index >= count) {
            return null;
        }
        AbstractInsnNode value = number.getNext();
        AbstractInsnNode store = value == null ? null : value.getNext();
        return store != null && value.getOpcode() == Opcodes.ICONST_1 && store.getOpcode() == Opcodes.BASTORE
                ? store.getNext() : null;
    }

    /** Asks the agent for the probes: {@code $JaCoCo.data.equals(array of class id, class name, and count)}. */
    private static List<String> access(String owner) {
        return List.of(Opcodes.GETSTATIC + " java/lang/$JaCoCo.data Ljava/lang/Object;",
                text(Opcodes.ICONST_3), Opcodes.ANEWARRAY + " java/lang/Object",
                text(Opcodes.DUP), text(Opcodes.ICONST_0), "long",
                Opcodes.INVOKESTATIC + " java/lang/Long.valueOf(J)Ljava/lang/Long;false", text(Opcodes.AASTORE),
                text(Opcodes.DUP), text(Opcodes.ICONST_1), constant(owner), text(Opcodes.AASTORE),
                text(Opcodes.DUP), text(Opcodes.ICONST_2), COUNT,
                Opcodes.INVOKESTATIC + " java/lang/Integer.valueOf(I)Ljava/lang/Integer;false", text(Opcodes.AASTORE),
                text(Opcodes.DUP_X1), Opcodes.INVOKEVIRTUAL + " java/lang/Object.equals(Ljava/lang/Object;)Zfalse",
                text(Opcodes.POP), text(Opcodes.ICONST_0), text(Opcodes.AALOAD), Opcodes.CHECKCAST + " " + ARRAY);
    }

    private static int countIn(MethodNode init) {
        List<AbstractInsnNode> code = code(init);
        for (int i = 1; i < code.size(); i++) {
            if (code.get(i) instanceof MethodInsnNode call && call.owner.equals("java/lang/Integer")) {
                Integer count = pushed(code.get(i - 1));
                return count == null ? -1 : count;
            }
        }
        return -1;
    }

    private static boolean isExactly(MethodNode method, List<String> expected, int count) {
        List<AbstractInsnNode> code = code(method);
        return method.tryCatchBlocks.isEmpty() && code.size() == expected.size() && matches(code, expected, count);
    }

    private static boolean matches(List<AbstractInsnNode> code, List<String> expected, int count) {
        for (int i = 0; i < expected.size(); i++) {
            Integer number = expected.get(i).equals(COUNT) ? pushed(code.get(i)) : null;
            if (number == null ? !expected.get(i).equals(text(code.get(i))) : number != count) {
                return false;
            }
        }
        return true;
    }

    private static List<AbstractInsnNode> code(MethodNode method) {
        List<AbstractInsnNode> result = new ArrayList<>();
        for (AbstractInsnNode node : method.instructions) {
            if (node.getOpcode() >= 0) {
                result.add(node);
            }
        }
        return result;
    }

    private static AbstractInsnNode next(AbstractInsnNode label) {
        AbstractInsnNode node = label;
        while (node != null && node.getOpcode() < 0) {
            node = node.getNext();
        }
        return node;
    }

    private static Integer pushed(AbstractInsnNode node) {
        if (node instanceof InsnNode && node.getOpcode() >= Opcodes.ICONST_M1 && node.getOpcode() <= Opcodes.ICONST_5) {
            return node.getOpcode() - Opcodes.ICONST_0;
        }
        if (node instanceof IntInsnNode push && push.getOpcode() != Opcodes.NEWARRAY) {
            return push.operand;
        }
        return node instanceof LdcInsnNode load && load.cst instanceof Integer number ? number : null;
    }

    private static String text(int opcode) {
        return Integer.toString(opcode);
    }

    private static String constant(Object value) {
        return value instanceof Long ? "long" : "constant " + value.getClass().getName() + " " + value;
    }

    private static String text(AbstractInsnNode node) {
        return switch (node) {
            case InsnNode x -> text(x.getOpcode());
            case JumpInsnNode x -> text(x.getOpcode());
            case TypeInsnNode x -> x.getOpcode() + " " + x.desc;
            case FieldInsnNode x -> x.getOpcode() + " " + x.owner + "." + x.name + " " + x.desc;
            case MethodInsnNode x -> x.getOpcode() + " " + x.owner + "." + x.name + x.desc + x.itf;
            case LdcInsnNode x -> constant(x.cst);
            default -> "other";
        };
    }

    @SafeVarargs
    private static List<String> join(List<String>... parts) {
        List<String> result = new ArrayList<>();
        for (List<String> part : parts) {
            result.addAll(part);
        }
        return result;
    }
}
