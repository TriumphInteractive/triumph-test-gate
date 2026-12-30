package com.triumphinteractive.testgate.core.graph;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Evidence for the narrow case of a private inner object constructed and consumed in one Jupiter test. */
final class LocalTestDouble {

    private static final String TEST = "org/junit/jupiter/api/Test";

    private LocalTestDouble() {
    }

    /** No constructor in the chain may publish the receiver. Allow javac's null check and assignment of the outer object. */
    static boolean plainConstructor(ClassNode node, String outer) {
        String descriptor = outer == null ? "()V" : "(L" + outer + ";)V";
        for (MethodNode method : node.methods) {
            if (!method.name.equals("<init>") || !method.desc.equals(descriptor)) {
                continue;
            }
            AbstractInsnNode op = next(method.instructions.getFirst());
            if (outer != null) {
                op = afterNullCheck(op);
            }
            if (outer != null && load(op, 0) && load(op.getNext(), 1)
                    && op.getNext().getNext() instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTFIELD
                    && put.owner.equals(node.name) && put.name.equals("this$0")) {
                op = next(put.getNext());
            }
            return load(op, 0) && op.getNext() instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKESPECIAL && call.owner.equals(node.superName)
                    && call.name.equals("<init>") && call.desc.equals("()V")
                    && next(call.getNext()) != null && next(call.getNext()).getOpcode() == Opcodes.RETURN
                    && method.tryCatchBlocks.isEmpty();
        }
        return false;
    }

    private static AbstractInsnNode next(AbstractInsnNode op) {
        while (op != null && op.getOpcode() < 0) {
            op = op.getNext();
        }
        return op;
    }

    /** Since Java 25, javac starts with Objects.requireNonNull(outer), which sees nothing of the new object. */
    private static AbstractInsnNode afterNullCheck(AbstractInsnNode op) {
        if (load(op, 1) && op.getNext() != null && op.getNext().getOpcode() == Opcodes.DUP
                && op.getNext().getNext() instanceof MethodInsnNode check && check.getOpcode() == Opcodes.INVOKESTATIC
                && check.owner.equals("java/util/Objects") && check.name.equals("requireNonNull")
                && check.desc.equals("(Ljava/lang/Object;)Ljava/lang/Object;")
                && check.getNext() != null && check.getNext().getOpcode() == Opcodes.POP
                && check.getNext().getNext() != null && check.getNext().getNext().getOpcode() == Opcodes.POP) {
            return next(check.getNext().getNext().getNext());
        }
        return op;
    }

    private static boolean load(AbstractInsnNode op, int slot) {
        return op instanceof VarInsnNode var && var.getOpcode() == Opcodes.ALOAD && var.var == slot;
    }

    /** The inner type needs its enclosing instance and cannot be a static provider or an independent component. */
    static boolean privateMember(ClassNode node, InnerClassNode self) {
        if (self == null || self.outerName == null || (self.access & Opcodes.ACC_PRIVATE) == 0
                || (self.access & Opcodes.ACC_STATIC) != 0 || (node.access & Opcodes.ACC_FINAL) == 0
                || !self.outerName.equals(node.nestHostClass) || !node.interfaces.isEmpty()) {
            return false;
        }
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>")) {
                if (!method.desc.equals("(L" + self.outerName + ";)V")) {
                    return false;
                }
            } else {
                // A callback could leak the object even if its caller discarded it.
                for (AbstractInsnNode op : method.instructions) {
                    if (load(op, 0) || op.getOpcode() == Opcodes.INVOKEDYNAMIC || op.getOpcode() == Opcodes.LDC
                            || op instanceof TypeInsnNode type && type.desc.equals(node.name)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Only new Member(this).method(), with no opportunity to store, return or pass the instance. */
    static Set<String> calls(ClassNode node, ScannedClass owner) {
        if (owner.memberClasses.size() != 1 || !owner.annotations.equals(Set.of(TEST))
                || (owner.access & Opcodes.ACC_FINAL) == 0 || !owner.interfaces.isEmpty()
                || !"java/lang/Object".equals(owner.superName) || !node.fields.isEmpty()
                || owner.outerName != null || owner.localOrAnonymous) {
            return Set.of();
        }
        String member = owner.memberClasses.getFirst();
        Set<String> calls = new HashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode op : method.instructions) {
                if (op.getOpcode() == Opcodes.INVOKEDYNAMIC || op.getOpcode() == Opcodes.LDC) {
                    return Set.of();
                }
                if (op instanceof TypeInsnNode create && create.getOpcode() == Opcodes.NEW
                        && create.desc.equals(member)) {
                    AbstractInsnNode dup = op.getNext();
                    if (method.visibleAnnotations == null || method.visibleAnnotations.stream()
                            .noneMatch(annotation -> annotation.desc.equals("L" + TEST + ";"))
                            || dup == null || dup.getOpcode() != Opcodes.DUP || !load(dup.getNext(), 0)
                            || !(dup.getNext().getNext() instanceof MethodInsnNode init)
                            || init.getOpcode() != Opcodes.INVOKESPECIAL || !init.owner.equals(member)
                            || !init.name.equals("<init>") || !init.desc.equals("(L" + owner.name + ";)V")
                            || !(init.getNext() instanceof MethodInsnNode use)
                            || use.getOpcode() != Opcodes.INVOKEVIRTUAL || !use.owner.equals(member)
                            || !use.desc.startsWith("()")) {
                        return Set.of();
                    }
                    calls.add(use.name + use.desc);
                }
            }
        }
        return calls;
    }

    static void narrow(Map<String, ScannedClass> scanned, Map<String, ClassInfo> classes,
            Set<String> tests, Set<Edge> edges, Set<String> different) {
        Map<String, String> candidates = new HashMap<>();
        Map<String, String> members = new HashMap<>();
        for (ScannedClass member : scanned.values()) {
            if (!member.privateMember || !member.plainConstructor || !member.annotations.isEmpty()
                    || !classes.get(member.name).testClass() || different.contains(member.name)
                    || different.contains(member.outerName) || different.contains(member.superName)) {
                continue;
            }
            ScannedClass owner = scanned.get(member.outerName);
            ScannedClass parent = scanned.get(member.superName);
            if (owner == null || !tests.contains(owner.name) || !classes.get(owner.name).testClass()
                    || owner.localCalls.isEmpty()
                    || !owner.memberClasses.contains(member.name)
                    || !member.methodDigests.keySet().containsAll(owner.localCalls)
                    || parent == null || !parent.plainConstructor || !"java/lang/Object".equals(parent.superName)
                    || !parent.interfaces.isEmpty() || !parent.annotations.isEmpty()) {
                continue;
            }
            candidates.put(NodeIds.classNode(member.name), NodeIds.classNode(owner.name));
            members.put(NodeIds.classNode(owner.name), NodeIds.classNode(member.name));
        }
        if (candidates.isEmpty()) {
            return;
        }
        for (Edge edge : edges) {
            String member = members.get(edge.target());
            if (member != null && !edge.source().equals(member)
                    && !edge.source().equals(NodeIds.testNode(edge.target().substring(NodeIds.CLASS.length())
                            .replace('/', '.')))) {
                candidates.remove(member);
            }
            String owner = candidates.get(edge.target());
            if (owner != null && !edge.kind().equals(EdgeKinds.SUBTYPE)
                    && (!owner.equals(edge.source()) || !edge.kind().equals(EdgeKinds.TYPE))) {
                candidates.remove(edge.target());
            }
        }
        // Keep the ordinary supertype link, owner references, all lambda edges and explicit test links.
        edges.removeIf(edge -> edge.kind().equals(EdgeKinds.SUBTYPE) && (candidates.containsKey(edge.target())
                || edge.target().startsWith(NodeIds.DISPATCH) && candidates.containsKey(
                        NodeIds.CLASS + edge.target().substring(NodeIds.DISPATCH.length()))));
    }
}
