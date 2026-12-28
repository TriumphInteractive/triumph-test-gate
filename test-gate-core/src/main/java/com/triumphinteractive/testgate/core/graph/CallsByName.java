package com.triumphinteractive.testgate.core.graph;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Texts that can be the name of a method that is called: by reflection, by {@code invokeMethod}, by a method pointer or the
 * spread operator of Groovy. Only next to such a call is a text the name of a method. Alone it can be a word like any
 * other, for example the action of a URL mapping.
 */
final class CallsByName {

    private static final Set<String> METHODS = Set.of("invokeMethod", "getMethodPointer", "getMetaMethod", "pickMethod",
            "respondsTo", "getMethod", "getDeclaredMethod", "findVirtual", "findStatic",
            // A condition of Spock that is a call.
            "verifyMethodCondition");

    private CallsByName() {
    }

    /**
     * The texts in methods that also call something by its name, without the elements of arrays, lists, and maps.
     *
     * @param known texts that are known not to matter
     */
    static Set<String> names(ClassNode node, GroovyTables tables, Predicate<String> wanted,
            Set<AbstractInsnNode> known) {
        // A classic call site has its name in the table of the class, so there the class counts as a whole.
        boolean everywhere = tables.names().values().stream().anyMatch(METHODS::contains);
        Set<String> result = new HashSet<>();
        for (MethodNode method : node.methods) {
            if (GroovyTables.isNameTable(method.name, method.desc)) {
                continue;
            }
            Set<String> found = new HashSet<>();
            boolean callsByName = everywhere;
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof LdcInsnNode constant && constant.cst instanceof String text
                        && wanted.test(text) && !known.contains(constant)) {
                    // Few other things have this name, and the class must name the runtime too, or be one of Groovy.
                    if (text.equals("exec")) {
                        result.add(text);
                    } else if (!isStored(constant)) {
                        found.add(text);
                    }
                }
                callsByName |= isCallByName(instruction);
            }
            if (callsByName) {
                result.addAll(found);
            }
        }
        return result;
    }

    private static boolean isCallByName(AbstractInsnNode instruction) {
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            return dynamic.bsmArgs.length > 0 && dynamic.bsmArgs[0] instanceof String name && METHODS.contains(name);
        }
        return instruction instanceof MethodInsnNode call && (METHODS.contains(call.name)
                || call.name.startsWith("invoke") && (call.owner.endsWith("/ScriptBytecodeAdapter")
                        || call.owner.endsWith("/InvokerHelper")));
    }

    /** Whether the next instruction puts the text into an array, as the compiler also does for a list or a map. */
    private static boolean isStored(AbstractInsnNode constant) {
        AbstractInsnNode next = constant.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next != null && next.getOpcode() == Opcodes.AASTORE;
    }
}
