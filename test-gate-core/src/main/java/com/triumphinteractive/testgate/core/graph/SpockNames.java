package com.triumphinteractive.testgate.core.graph;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;

/**
 * Spock makes a text of the name of a method in two places. In a condition such as {@code js.exec('x')} it calls the
 * method itself, and in a part of one such as {@code js.exec('x') == 1} Groovy does, with the receiver and the arguments. In an interaction such as
 * {@code 1 * service.execute(_)} the name only says which calls of the mock are meant. Geb does it too: for
 * {@code waitFor { js.exec('x') }} it asks first whether the method has a result, and then makes an ordinary call.
 * Groovy itself does it for a call of a method of the superclass.
 */
final class SpockNames {

    private static final String CONDITIONS = "org/spockframework/runtime/SpockRuntime";
    private static final String GROOVY = "org/codehaus/groovy/runtime/ScriptBytecodeAdapter";
    private static final Set<String> OF_GROOVY = Set.of("invokeMethodN", "invokeMethodNSafe", "invokeMethod0",
            "invokeMethod0Safe", "invokeMethodOnSuperN", "invokeMethodOnSuper0");
    private static final String INTERACTIONS = "org/spockframework/mock/runtime/InteractionBuilder";

    /** Has only {@code isVoidMethod(receiver, name, arguments)}. */
    private static final String GEB = "geb/transform/implicitassertions/Runtime";

    private SpockNames() {
    }

    /** The texts with a wanted name that start no process. A call that this class cannot follow is missing. */
    static Set<AbstractInsnNode> withoutStart(ClassNode node, GroovyTables tables, Predicate<String> wanted) {
        Set<AbstractInsnNode> result = new HashSet<>();
        for (MethodNode method : node.methods) {
            boolean named = false;
            boolean calls = false;
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof LdcInsnNode constant && constant.cst instanceof String text
                        && wanted.test(text)) {
                    named = true;
                    if (next(constant) instanceof MethodInsnNode call && call.owner.equals(INTERACTIONS)
                            && call.name.equals("addEqualMethodName")) {
                        result.add(constant);
                    }
                }
                calls |= isCallByName(instruction)
                        || instruction instanceof LdcInsnNode type && type.cst.equals(Type.getObjectType(GEB));
            }
            // Without a table there are no classic call sites.
            Map<AbstractInsnNode, String> sites = !named || !calls ? null
                    : tables.names().isEmpty() ? Map.of() : tables.callSites(method);
            if (sites != null) {
                addCalls(result, node, method, sites, wanted);
            }
        }
        return result;
    }

    private static void addCalls(Set<AbstractInsnNode> result, ClassNode node, MethodNode method,
            Map<AbstractInsnNode, String> sites, Predicate<String> wanted) {
        Operands operands;
        try {
            operands = new Operands(node, method, sites);
        } catch (AnalyzerException e) {
            return;
        }
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof InvokeDynamicInsnNode || instruction instanceof MethodInsnNode site
                    && site.owner.equals(Operands.CALL_SITE)) {
                result.addAll(operands.textsWithType(instruction, GEB));
            } else if (isCallByName(instruction)) {
                Operands.CallByName call = operands.byName((MethodInsnNode) instruction);
                if (call != null && wanted.test((String) call.name().cst)
                        && !ProcessStarters.isDynamicStart((String) call.name().cst, call.operands())) {
                    result.add(call.name());
                }
            }
        }
    }

    private static boolean isCallByName(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call
                && (call.owner.equals(CONDITIONS) && call.name.equals("verifyMethodCondition")
                        || call.owner.equals(GROOVY) && OF_GROOVY.contains(call.name));
    }

    private static AbstractInsnNode next(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }
}
