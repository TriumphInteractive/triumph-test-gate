package com.triumphinteractive.testgate.core.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;

/**
 * The calls that Groovy makes through its classic call sites, with what the code shows about the receiver
 * and the arguments, see {@link Operands}. The compiler takes the call site from
 * its array, evaluates the receiver and the arguments, and calls the site, so the sites nest like the expressions.
 */
final class ClassicCalls {

    private static final String CLOSURE = "groovy/lang/Closure";

    private ClassicCalls() {
    }

    /** Gets the name of the call, and its receiver and arguments. */
    interface Test {
        boolean matches(String name, List<Operands.Operand> operands);
    }

    /**
     * Whether a call matches. A method that this class does not understand counts if it has a site with such a name.
     *
     * @param wanted the names to look for
     */
    static boolean anyMatch(ClassNode node, GroovyTables tables, Predicate<String> wanted, Test test) {
        if (tables.names().values().stream().noneMatch(wanted)) {
            return false;
        }
        for (MethodNode method : node.methods) {
            Map<AbstractInsnNode, String> sites = tables.callSites(method);
            if (sites == null) {
                return true;
            }
            if (sites.values().stream().anyMatch(wanted)) {
                Boolean found = find(node, method, sites, wanted, test);
                if (found == null || found) {
                    return true;
                }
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

    /** @return null if the calls do not nest as expected, or the code cannot be followed */
    private static Boolean find(ClassNode node, MethodNode method, Map<AbstractInsnNode, String> sites,
            Predicate<String> wanted, Test test) {
        Operands operands;
        try {
            operands = new Operands(node, method, sites);
        } catch (AnalyzerException e) {
            return null;
        }
        boolean[] found = new boolean[1];
        boolean known = visit(method, sites, (site, name, call) -> {
            if (!wanted.test(name)) {
                return;
            }
            List<Operands.Operand> of = switch (call.name) {
                case "call", "callSafe" -> operands.of(call);
                // The object itself. A closure passes the call on to its delegate.
                case "callCurrent" -> CLOSURE.equals(node.superName) ? ofDelegate(operands.of(call)) : List.of();
                default -> List.of();
            };
            found[0] |= !of.isEmpty() && test.matches(name, of);
        });
        return known ? found[0] : null;
    }

    private static List<Operands.Operand> ofDelegate(List<Operands.Operand> operands) {
        if (operands.isEmpty()) {
            return operands;
        }
        List<Operands.Operand> result = new ArrayList<>(operands);
        result.set(0, new Operands.Operand("L" + CLOSURE + ";", null));
        return result;
    }

    /** @return false if the calls do not nest as expected */
    private static boolean visit(MethodNode method, Map<AbstractInsnNode, String> sites, Visitor visitor) {
        Map<AbstractInsnNode, String> taken = new HashMap<>();
        sites.forEach((push, name) -> taken.put(next(push), name));
        Deque<AbstractInsnNode> open = new ArrayDeque<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (taken.containsKey(instruction)) {
                open.push(instruction);
            } else if (instruction instanceof MethodInsnNode call && call.owner.equals(Operands.CALL_SITE)) {
                if (open.isEmpty()) {
                    return false;
                }
                AbstractInsnNode site = open.pop();
                visitor.call(site, taken.get(site), call);
            }
        }
        return open.isEmpty();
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
