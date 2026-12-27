package com.triumphinteractive.testgate.core.graph;

import java.util.regex.Pattern;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Finds classes that use the resolver of resource patterns of Spring only to look for other files than classes: each use
 * is {@code new PathMatchingResourcePatternResolver().getResources("...")} with a constant that ends in such a type of file.
 */
final class ResourcePatterns {

    static final String RESOLVER = "org/springframework/core/io/support/PathMatchingResourcePatternResolver";

    /** The creation of the resolver and the owner of the call. */
    private static final int MENTIONS_OF_A_SEARCH = 2;
    /** Nothing in here contains classes or sources of classes. Only a URL can have a part after the name of the file. */
    private static final Pattern OTHER_FILES = Pattern.compile(
            "(classpath[*]?:)?[\\w/*.-]+[.](properties|xml|ya?ml|json|sql|csv|txt|md|html|css|js)");

    private ResourcePatterns() {
    }

    /**
     * @param mentions how often the class file names the resolver in any other place than the call of its constructor
     * @return false also if the class does not use the resolver
     */
    static boolean onlyOtherFiles(ClassNode node, int mentions) {
        int searches = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (isSearch(instruction)) {
                    searches++;
                }
            }
        }
        return searches > 0 && mentions == searches * MENTIONS_OF_A_SEARCH && !RESOLVER.equals(node.superName);
    }

    private static boolean isSearch(AbstractInsnNode creation) {
        AbstractInsnNode copy = next(creation);
        AbstractInsnNode constructor = next(copy);
        AbstractInsnNode pattern = next(constructor);
        return creation instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW && type.desc.equals(RESOLVER)
                && copy != null && copy.getOpcode() == Opcodes.DUP
                && constructor instanceof MethodInsnNode init && init.name.equals("<init>") && init.desc.equals("()V")
                && pattern instanceof LdcInsnNode constant && constant.cst instanceof String text
                && OTHER_FILES.matcher(text).matches()
                && next(pattern) instanceof MethodInsnNode call && call.name.equals("getResources")
                && call.owner.equals(RESOLVER);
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
