package com.triumphinteractive.testgate.runtime;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Decides whether a loaded class does what its class file says, apart from the probes of JaCoCo. Everything outside of
 * the code must be equal. The code of a method is followed from its entry in both classes at the same time, over
 * jumps and handlers, and each step must be equal; so it does not matter how the probes have moved the jumps.
 */
final class ClassComparison {

    private ClassComparison() {
    }

    static boolean sameApartFromProbes(byte[] classFile, byte[] loaded) {
        ClassNode original = read(classFile);
        ClassNode changed = read(loaded);
        boolean probed = JacocoProbes.areIn(changed);
        boolean addsInitializer = probed && addsInitializer(original, changed);
        JacocoProbes probes = probed ? JacocoProbes.of(changed, addsInitializer)
                : JacocoProbes.withoutMembers(changed);
        if (JacocoProbes.areIn(original) || probed && probes == null
                || !Arrays.equals(withoutCode(classFile, false), withoutCode(loaded, addsInitializer))) {
            return false;
        }
        Map<String, MethodNode> expected = new HashMap<>();
        original.methods.forEach(method -> expected.put(method.name + method.desc, method));
        for (MethodNode method : changed.methods) {
            MethodNode before = expected.get(method.name + method.desc);
            // Without a counterpart, it is a member of JaCoCo that was checked above.
            if (before != null && !sameCode(probes, before, method)) {
                return false;
            }
        }
        return true;
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode result = new ClassNode();
        new ClassReader(bytes).accept(result, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result;
    }

    /** An interface has no other place in which JaCoCo could set its field. */
    private static boolean addsInitializer(ClassNode original, ClassNode changed) {
        return (changed.access & Opcodes.ACC_INTERFACE) != 0
                && changed.methods.stream().anyMatch(method -> method.name.equals("<clinit>"))
                && original.methods.stream().noneMatch(method -> method.name.equals("<clinit>"));
    }

    /** Written with a constant pool of its own, because that of the class differs with the code. */
    private static byte[] withoutCode(byte[] bytes, boolean dropInitializer) {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                return name.equals(JacocoProbes.DATA) ? null : super.visitField(access, name, descriptor, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                return name.equals(JacocoProbes.INIT) || dropInitializer && name.equals("<clinit>") ? null
                        : super.visitMethod(access, name, descriptor, signature, exceptions);
            }
        }, ClassReader.SKIP_CODE);
        return writer.toByteArray();
    }

    private static boolean sameCode(JacocoProbes probes, MethodNode original, MethodNode changed) {
        if (original.instructions.size() == 0 || changed.instructions.size() == 0) {
            return original.instructions.size() == changed.instructions.size();
        }
        int first = (Type.getArgumentsAndReturnSizes(original.desc) >> 2)
                - ((original.access & Opcodes.ACC_STATIC) != 0 ? 1 : 0);
        if (probes == null) {
            return new Walk(original, changed, first, null, -1).same(changed.instructions.getFirst());
        }
        VarInsnNode store = probes.store(changed, first);
        return store != null && new Walk(original, changed, first, probes, store.var).same(store.getNext());
    }

    /** Follows the code of a method in both classes. */
    private static final class Walk {

        private record Step(AbstractInsnNode original, AbstractInsnNode changed) {
        }

        private final MethodNode original;
        private final MethodNode changed;
        /** The first variable that is no parameter. */
        private final int first;
        /** Null if there are none. */
        private final JacocoProbes probes;
        private final int variable;
        private final Set<Step> seen = new HashSet<>();
        private final Deque<Step> open = new ArrayDeque<>();

        private Walk(MethodNode original, MethodNode changed, int first, JacocoProbes probes, int variable) {
            this.original = original;
            this.changed = changed;
            this.first = first;
            this.probes = probes;
            this.variable = variable;
        }

        private boolean same(AbstractInsnNode start) {
            follow(original.instructions.getFirst(), start);
            while (!open.isEmpty()) {
                Step step = open.pop();
                if (!sameStep(step.original, step.changed) || !sameHandlers(step.original, step.changed)) {
                    return false;
                }
            }
            return true;
        }

        private void follow(AbstractInsnNode from, AbstractInsnNode to) {
            Step step = new Step(skip(original, from, null), skip(changed, to, probes));
            // Without an instruction on both sides, both are an empty endless loop.
            if ((step.original != null || step.changed != null) && seen.add(step)) {
                open.push(step);
            }
        }

        /** The next instruction that does something, or null if there is none. */
        private AbstractInsnNode skip(MethodNode method, AbstractInsnNode start, JacocoProbes probes) {
            AbstractInsnNode node = start;
            for (int i = 0; i <= method.instructions.size() && node != null; i++) {
                if (node.getOpcode() == Opcodes.GOTO) {
                    node = ((JumpInsnNode) node).label;
                } else if (node.getOpcode() < 0) {
                    node = node.getNext();
                } else {
                    AbstractInsnNode next = probes == null ? null : probes.after(node, variable);
                    if (next == null) {
                        return node;
                    }
                    node = next;
                }
            }
            return null;
        }

        private boolean sameStep(AbstractInsnNode a, AbstractInsnNode b) {
            if (a == null || b == null) {
                return false;
            }
            if (a instanceof JumpInsnNode from && b instanceof JumpInsnNode to) {
                if (from.getOpcode() == Opcodes.JSR || to.getOpcode() == Opcodes.JSR) {
                    return false;
                }
                boolean inverted = to.getOpcode() == inverted(from.getOpcode());
                follow(from.label, inverted ? to.getNext() : to.label);
                follow(from.getNext(), inverted ? to.label : to.getNext());
                return inverted || from.getOpcode() == to.getOpcode();
            }
            if (a.getOpcode() != b.getOpcode() || a.getType() != b.getType()) {
                return false;
            }
            if (a instanceof TableSwitchInsnNode from && b instanceof TableSwitchInsnNode to) {
                return from.min == to.min && from.max == to.max && follow(from.labels, to.labels, from.dflt, to.dflt);
            }
            if (a instanceof LookupSwitchInsnNode from && b instanceof LookupSwitchInsnNode to) {
                return from.keys.equals(to.keys) && follow(from.labels, to.labels, from.dflt, to.dflt);
            }
            if (!sameOperands(a, b)) {
                return false;
            }
            if (a.getOpcode() != Opcodes.ATHROW
                    && (a.getOpcode() < Opcodes.IRETURN || a.getOpcode() > Opcodes.RETURN)) {
                follow(a.getNext(), b.getNext());
            }
            return true;
        }

        private static int inverted(int opcode) {
            return opcode >= Opcodes.IFNULL ? opcode ^ 1 : (opcode + 1 ^ 1) - 1;
        }

        private boolean follow(List<LabelNode> from, List<LabelNode> to, LabelNode fromDefault, LabelNode toDefault) {
            if (from.size() != to.size()) {
                return false;
            }
            for (int i = 0; i < from.size(); i++) {
                follow(from.get(i), to.get(i));
            }
            follow(fromDefault, toDefault);
            return true;
        }

        private boolean sameOperands(AbstractInsnNode a, AbstractInsnNode b) {
            return switch (a) {
                case InsnNode x -> true;
                case IntInsnNode x -> x.operand == ((IntInsnNode) b).operand;
                case VarInsnNode x -> moved(x.var) == ((VarInsnNode) b).var;
                case IincInsnNode x -> moved(x.var) == ((IincInsnNode) b).var && x.incr == ((IincInsnNode) b).incr;
                case TypeInsnNode x -> x.desc.equals(((TypeInsnNode) b).desc);
                case LdcInsnNode x -> sameConstant(x.cst, ((LdcInsnNode) b).cst);
                case MultiANewArrayInsnNode x -> x.desc.equals(((MultiANewArrayInsnNode) b).desc)
                        && x.dims == ((MultiANewArrayInsnNode) b).dims;
                case FieldInsnNode x -> {
                    FieldInsnNode y = (FieldInsnNode) b;
                    yield x.owner.equals(y.owner) && x.name.equals(y.name) && x.desc.equals(y.desc);
                }
                case MethodInsnNode x -> {
                    MethodInsnNode y = (MethodInsnNode) b;
                    yield x.owner.equals(y.owner) && x.name.equals(y.name) && x.desc.equals(y.desc) && x.itf == y.itf;
                }
                case InvokeDynamicInsnNode x -> {
                    InvokeDynamicInsnNode y = (InvokeDynamicInsnNode) b;
                    yield x.name.equals(y.name) && x.desc.equals(y.desc) && x.bsm.equals(y.bsm)
                            && Arrays.equals(x.bsmArgs, y.bsmArgs);
                }
                default -> false;
            };
        }

        private static boolean sameConstant(Object a, Object b) {
            // All NaN values are equal objects.
            return a.equals(b)
                    && (!(a instanceof Float x) || Float.floatToRawIntBits(x) == Float.floatToRawIntBits((Float) b))
                    && (!(a instanceof Double x)
                            || Double.doubleToRawLongBits(x) == Double.doubleToRawLongBits((Double) b));
        }

        /** The variables after the parameters move behind that of the probes. */
        private int moved(int number) {
            return probes != null && number >= first ? number - first + variable + 1 : number;
        }

        /** Whether an exception at this place goes the same way, whatever its type. */
        private boolean sameHandlers(AbstractInsnNode a, AbstractInsnNode b) {
            List<TryCatchBlockNode> from = handlers(original, a);
            List<TryCatchBlockNode> to = handlers(changed, b);
            if (from.size() != to.size()) {
                return false;
            }
            for (int i = 0; i < from.size(); i++) {
                if (!Objects.equals(from.get(i).type, to.get(i).type)) {
                    return false;
                }
                follow(from.get(i).handler, to.get(i).handler);
            }
            return true;
        }

        private static List<TryCatchBlockNode> handlers(MethodNode method, AbstractInsnNode node) {
            int index = method.instructions.indexOf(node);
            return method.tryCatchBlocks.stream().filter(block -> method.instructions.indexOf(block.start) <= index
                    && index < method.instructions.indexOf(block.end)).toList();
        }
    }
}
