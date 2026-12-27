package com.triumphinteractive.testgate.core.graph;

import java.util.List;
import java.util.regex.Pattern;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Finds classes that use the resolver of resource patterns of Spring only to look for other files than classes: each use
 * is {@code new PathMatchingResourcePatternResolver().getResources("...")} with a constant that ends in such a type of file.
 */
final class ResourcePatterns {

    static final String RESOLVER = "org/springframework/core/io/support/PathMatchingResourcePatternResolver";

    /** Nothing in here contains classes or sources of classes. */
    private static final Pattern OTHER_FILES = Pattern.compile(
            ".*[.](properties|xml|ya?ml|json|sql|csv|txt|md|html|css|js)");

    private ResourcePatterns() {
    }

    /** @return false also if the class does not use the resolver, or in a way that this method does not understand */
    static boolean onlyOtherFiles(ClassNode node) {
        if (RESOLVER.equals(node.superName) || node.fields.stream().anyMatch(ResourcePatterns::isMentioned)) {
            return false;
        }
        boolean found = false;
        for (MethodNode method : node.methods) {
            if (method.desc.contains(RESOLVER)) {
                return false;
            }
            AbstractInsnNode instruction = method.instructions.getFirst();
            while (instruction != null) {
                if (instruction.getOpcode() == Opcodes.NEW && ((TypeInsnNode) instruction).desc.equals(RESOLVER)) {
                    instruction = endOfSearch(instruction);
                    if (instruction == null) {
                        return false;
                    }
                    found = true;
                } else if (isMentioned(instruction)) {
                    return false;
                }
                instruction = instruction.getNext();
            }
        }
        return found;
    }

    /** @return the call of {@code getResources}, or {@code null} if anything else follows */
    private static AbstractInsnNode endOfSearch(AbstractInsnNode creation) {
        AbstractInsnNode copy = next(creation);
        AbstractInsnNode constructor = next(copy);
        AbstractInsnNode pattern = next(constructor);
        AbstractInsnNode search = next(pattern);
        return copy != null && copy.getOpcode() == Opcodes.DUP
                && constructor instanceof MethodInsnNode init && init.name.equals("<init>") && init.desc.equals("()V")
                && pattern instanceof LdcInsnNode constant && constant.cst instanceof String text
                && OTHER_FILES.matcher(text).matches()
                && search instanceof MethodInsnNode call && call.name.equals("getResources")
                && call.owner.equals(RESOLVER) ? search : null;
    }

    private static boolean isMentioned(FieldNode field) {
        return field.desc.contains(RESOLVER);
    }

    private static boolean isMentioned(AbstractInsnNode instruction) {
        return switch (instruction) {
            case TypeInsnNode type -> type.desc.contains(RESOLVER);
            case FieldInsnNode field -> field.owner.contains(RESOLVER) || field.desc.contains(RESOLVER);
            case MethodInsnNode method -> method.owner.contains(RESOLVER) || method.desc.contains(RESOLVER);
            case MultiANewArrayInsnNode array -> array.desc.contains(RESOLVER);
            case InvokeDynamicInsnNode dynamic -> dynamic.desc.contains(RESOLVER)
                    || List.of(dynamic.bsmArgs).toString().contains(RESOLVER);
            case LdcInsnNode constant -> constant.cst instanceof Type type && type.getDescriptor().contains(RESOLVER)
                    || constant.cst.toString().replace('.', '/').contains(RESOLVER);
            default -> false;
        };
    }

    /** Skips labels, line numbers, and frames. */
    private static AbstractInsnNode next(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction == null ? null : instruction.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }
}
