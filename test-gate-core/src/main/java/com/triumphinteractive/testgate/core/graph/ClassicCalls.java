package com.triumphinteractive.testgate.core.graph;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The calls that Groovy makes through its classic call sites, with the types that the code shows: a descriptor as an
 * {@code invokedynamic} call has it, with {@code Object} for everything unknown. The compiler takes the call site from
 * its array, evaluates the receiver and the arguments, and calls the site, so the sites nest like the expressions.
 */
final class ClassicCalls {

    private static final String CALL_SITE = "org/codehaus/groovy/runtime/callsite/CallSite";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String CLOSURE = "groovy/lang/Closure";

    private ClassicCalls() {
    }

    /**
     * Whether a call matches. A method that this class does not understand counts if it has a site with such a name.
     *
     * @param test gets the name and the descriptor
     */
    static boolean anyMatch(ClassNode node, GroovyTables tables, BiPredicate<String, String> test) {
        // Without a match for unknown types there is nothing to look for in the methods.
        if (tables.names().values().stream().noneMatch(name -> test.test(name, "(" + OBJECT + ")" + OBJECT))) {
            return false;
        }
        for (MethodNode method : node.methods) {
            Map<AbstractInsnNode, String> sites = tables.callSites(method);
            Boolean found = sites == null ? null : find(node, method, sites, test);
            if (found == null || found) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds the names of all methods that the class calls.
     *
     * @return false if there is a method that this class does not understand
     */
    static boolean addNames(ClassNode node, GroovyTables tables, Set<String> others, Set<String> own) {
        for (MethodNode method : node.methods) {
            Map<AbstractInsnNode, String> sites = tables.callSites(method);
            if (sites == null || !visit(method, sites, (site, name, call) -> {
                switch (call.name) {
                    case "call", "callSafe" -> others.add(name);
                    case "callCurrent", "callCurrentSafe", "callStatic" -> own.add(name);
                    default -> {
                        // A property or a constructor.
                    }
                }
            })) {
                return false;
            }
        }
        return true;
    }

    private interface Visitor {
        void call(AbstractInsnNode site, String name, MethodInsnNode call);
    }

    /** @return null if the calls do not nest as expected */
    private static Boolean find(ClassNode node, MethodNode method, Map<AbstractInsnNode, String> sites,
            BiPredicate<String, String> test) {
        boolean[] found = new boolean[1];
        boolean known = visit(method, sites, (site, name, call) -> {
            String descriptor = descriptor(node, site, call);
            found[0] |= descriptor != null && test.test(name, descriptor);
        });
        return known ? found[0] : null;
    }

    /** @return false if the calls do not nest as expected */
    private static boolean visit(MethodNode method, Map<AbstractInsnNode, String> sites, Visitor visitor) {
        Map<AbstractInsnNode, String> taken = new HashMap<>();
        sites.forEach((push, name) -> taken.put(next(push), name));
        Deque<AbstractInsnNode> open = new ArrayDeque<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (taken.containsKey(instruction)) {
                open.push(instruction);
            } else if (instruction instanceof MethodInsnNode call && call.owner.equals(CALL_SITE)) {
                if (open.isEmpty()) {
                    return false;
                }
                AbstractInsnNode site = open.pop();
                visitor.call(site, taken.get(site), call);
            }
        }
        return open.isEmpty();
    }

    /** @return null for a call that is never one of a method of another object */
    private static String descriptor(ClassNode node, AbstractInsnNode site, MethodInsnNode call) {
        String receiver;
        switch (call.name) {
            case "call", "callSafe" -> receiver = receiver(site);
            // The object itself. A closure passes the call on to its delegate.
            case "callCurrent" -> {
                if (!CLOSURE.equals(node.superName)) {
                    return null;
                }
                receiver = "L" + CLOSURE + ";";
            }
            default -> {
                return null;
            }
        }
        Type[] parameters = Type.getArgumentTypes(call.desc);
        AbstractInsnNode last = call.getPrevious();
        int count = parameters.length - 1;
        if (parameters[count].getSort() == Type.ARRAY) {
            if (!(last instanceof MethodInsnNode array) || !array.owner.endsWith("/ArrayUtil")) {
                // Any number of arguments, so also none.
                return "(" + receiver + ")" + OBJECT;
            }
            count = Type.getArgumentTypes(array.desc).length;
        }
        String only = count == 1 ? typeOf(last) : OBJECT;
        return "(" + receiver + only.repeat(count) + ")" + OBJECT;
    }

    /** The type of the field that the receiver is read from, if nothing happens to its value. */
    private static String receiver(AbstractInsnNode site) {
        AbstractInsnNode self = next(site);
        if (self instanceof VarInsnNode variable && variable.getOpcode() == Opcodes.ALOAD && variable.var == 0
                && next(self) instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
                && isNextOperand(next(field))) {
            return field.desc;
        }
        return OBJECT;
    }

    /** Whether the instruction puts another value on the stack, or is the call itself. */
    private static boolean isNextOperand(AbstractInsnNode instruction) {
        return switch (instruction) {
            case VarInsnNode variable -> variable.getOpcode() == Opcodes.ALOAD;
            // A class can be the target of a cast, and a text the name of a property of the value.
            case LdcInsnNode constant -> !(constant.cst instanceof Type)
                    && !(next(constant) instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC);
            case MethodInsnNode call -> call.owner.equals(CALL_SITE);
            case null, default -> false;
        };
    }

    /** The type of the value of this instruction. After the end of a condition, there are other values too. */
    private static String typeOf(AbstractInsnNode instruction) {
        if (instruction instanceof LdcInsnNode constant && constant.cst instanceof String) {
            return "Ljava/lang/String;";
        }
        if (instruction instanceof MethodInsnNode create && create.getOpcode() == Opcodes.INVOKESPECIAL
                && create.name.equals("<init>")) {
            return "L" + create.owner + ";";
        }
        return OBJECT;
    }

    /** Skips labels, line numbers, and frames. */
    private static AbstractInsnNode next(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }
}
