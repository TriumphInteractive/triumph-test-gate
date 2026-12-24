package com.triumphinteractive.testgate.core.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The two tables that Groovy numbers through a whole class: the names of classic (not invokedynamic) call sites, and
 * number literals. Method bodies contain only indexes, so one more call or literal shifts the bodies after it, and
 * another name at the same index leaves them alone. This class resolves the indexes.
 *
 * <p>A table in an unknown form is not a table: then its methods are digested like any other synthetic method, and
 * every user of the table contains the whole of it.
 */
final class GroovyTables {

    private static final String NAME_TABLE = "$createCallSiteArray_";
    private static final String NAME_TABLE_DESCRIPTOR = "([Ljava/lang/String;)V";
    private static final String GET_CALL_SITES = "$getCallSiteArray";
    private static final String CREATE_CALL_SITES = "$createCallSiteArray";
    private static final String CALL_SITES_DESCRIPTOR = "()[Lorg/codehaus/groovy/runtime/callsite/CallSite;";
    private static final String CALL_SITE_CACHE = "$callSiteArray";
    private static final String LITERAL = "$const$";
    private static final String LITERAL_TABLE = "__$swapInit()V";

    private final String owner;
    private final SortedMap<Integer, String> names = new TreeMap<>();
    private final Map<String, List<AbstractInsnNode>> literals = new HashMap<>();
    /** Name and descriptor of the methods that only fill or return a table. */
    private final Set<String> methods = new HashSet<>();

    GroovyTables(ClassNode node) {
        owner = node.name;
        Set<String> nameTables = new HashSet<>();
        boolean known = true;
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) == 0) {
                continue;
            }
            if (isNameTable(method.name, method.desc)) {
                known &= readNames(method);
                nameTables.add(method.name + method.desc);
            } else if (method.name.equals(GET_CALL_SITES) || method.name.equals(CREATE_CALL_SITES)) {
                nameTables.add(method.name + method.desc);
            } else if (isLiteralTable(method.name + method.desc) && readLiterals(node, method)) {
                methods.add(method.name + method.desc);
            }
        }
        if (known) {
            methods.addAll(nameTables);
        } else {
            names.clear();
        }
    }

    static boolean isNameTable(String name, String descriptor) {
        return name.startsWith(NAME_TABLE) && descriptor.equals(NAME_TABLE_DESCRIPTOR);
    }

    static boolean isLiteralTable(String nameAndDescriptor) {
        return nameAndDescriptor.equals(LITERAL_TABLE);
    }

    static boolean isLiteral(String field) {
        return field.startsWith(LITERAL);
    }

    boolean contains(String nameAndDescriptor) {
        return methods.contains(nameAndDescriptor);
    }

    /** Whether the instruction calls the table of number literals from the static initializer, as the compiler does. */
    boolean isLiteralSetup(MethodNode method, AbstractInsnNode instruction) {
        return isStaticInitializer(method) && contains(LITERAL_TABLE) && instruction instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals(owner)
                && isLiteralTable(call.name + call.desc);
    }

    /** Whether the method is a static initializer that does nothing but fill the table of number literals. */
    boolean isLiteralInitializer(MethodNode method) {
        if (!isStaticInitializer(method) || !method.tryCatchBlocks.isEmpty()) {
            return false;
        }
        AbstractInsnNode at = first(method);
        if (isCallSites(at) && hasOpcode(next(at), Opcodes.ASTORE)) {
            at = next(next(at));
        }
        return at != null && isLiteralSetup(method, at) && hasOpcode(next(at), Opcodes.RETURN)
                && next(next(at)) == null;
    }

    private static boolean isStaticInitializer(MethodNode method) {
        return method.name.equals("<clinit>") && method.desc.equals("()V");
    }

    /** All call site names by index. */
    SortedMap<Integer, String> names() {
        return names;
    }

    /** Instructions that compute a number literal, or {@code null} if the field is not a known one. */
    List<AbstractInsnNode> literal(String field) {
        return literals.get(field);
    }

    /**
     * The instructions that push the index of a call site, with the name of that site. {@code null} if the method uses
     * the array in a way that this class does not understand.
     */
    Map<AbstractInsnNode, String> callSites(MethodNode method) {
        Map<AbstractInsnNode, String> result = new IdentityHashMap<>();
        if (!contains(GET_CALL_SITES + CALL_SITES_DESCRIPTOR)) {
            return result;
        }
        Set<Integer> variables = new HashSet<>();
        Set<AbstractInsnNode> stores = new HashSet<>();
        List<AbstractInsnNode> arrays = new ArrayList<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (isCallSites(instruction)) {
                AbstractInsnNode next = next(instruction);
                if (next instanceof VarInsnNode store && store.getOpcode() == Opcodes.ASTORE) {
                    variables.add(store.var);
                    stores.add(store);
                } else {
                    arrays.add(instruction);
                }
            }
        }
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof VarInsnNode variable && variables.contains(variable.var)
                    && !stores.contains(variable)) {
                if (variable.getOpcode() != Opcodes.ALOAD) {
                    return null;
                }
                arrays.add(variable);
            }
        }
        for (AbstractInsnNode array : arrays) {
            AbstractInsnNode push = next(array);
            Integer index = integer(push);
            if (index == null || !names.containsKey(index) || !hasOpcode(next(push), Opcodes.AALOAD)) {
                return null;
            }
            result.put(push, names.get(index));
        }
        return result;
    }

    /** Expects {@code names[index] = "name"} and nothing else. */
    private boolean readNames(MethodNode method) {
        AbstractInsnNode at = first(method);
        while (hasOpcode(at, Opcodes.ALOAD)) {
            AbstractInsnNode push = next(at);
            Integer index = integer(push);
            if (index == null || !(next(push) instanceof LdcInsnNode constant)
                    || !(constant.cst instanceof String name) || !hasOpcode(next(constant), Opcodes.AASTORE)
                    || names.put(index, name) != null) {
                return false;
            }
            at = next(next(constant));
        }
        return hasOpcode(at, Opcodes.RETURN);
    }

    /**
     * Expects assignments of constants to generated fields, and the reset of the call site array. Anything else, or a
     * second assignment in another method, leaves the values with the static initializer that calls this method.
     */
    private boolean readLiterals(ClassNode node, MethodNode method) {
        Map<String, List<AbstractInsnNode>> found = new HashMap<>();
        List<AbstractInsnNode> value = new ArrayList<>();
        for (AbstractInsnNode at = first(method); at != null; at = next(at)) {
            if (at instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTSTATIC) {
                boolean reset = field.name.equals(CALL_SITE_CACHE) && value.size() == 1
                        && hasOpcode(value.getFirst(), Opcodes.ACONST_NULL);
                boolean literal = isLiteral(field.name) && isGenerated(node, field.name) && isConstant(value)
                        && found.put(field.name, value) == null;
                if (!field.owner.equals(owner) || !(reset || literal)) {
                    return false;
                }
                value = new ArrayList<>();
            } else if (isCallSites(at) && value.isEmpty() && hasOpcode(next(at), Opcodes.ASTORE)) {
                at = next(at);
            } else if (hasOpcode(at, Opcodes.RETURN) && value.isEmpty()) {
                if (next(at) != null || isAssignedElsewhere(node, method)) {
                    return false;
                }
                literals.putAll(found);
                return true;
            } else if (!hasOpcode(at, Opcodes.NOP)) {
                value.add(at);
            }
        }
        return false;
    }

    private static boolean isGenerated(ClassNode node, String fieldName) {
        int expected = Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC;
        return node.fields.stream()
                .anyMatch(field -> field.name.equals(fieldName) && (field.access & expected) == expected);
    }

    private boolean isAssignedElsewhere(ClassNode node, MethodNode table) {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (method != table && instruction instanceof FieldInsnNode field && field.owner.equals(owner)
                        && field.getOpcode() == Opcodes.PUTSTATIC && isLiteral(field.name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A pushed number, or {@code new BigDecimal("...")} and {@code new BigInteger("...")}. */
    private static boolean isConstant(List<AbstractInsnNode> value) {
        if (value.size() == 1) {
            int opcode = value.getFirst().getOpcode();
            return opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.LDC;
        }
        return value.size() == 4
                && value.get(0) instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW
                && (type.desc.equals("java/math/BigDecimal") || type.desc.equals("java/math/BigInteger"))
                && hasOpcode(value.get(1), Opcodes.DUP)
                && value.get(2) instanceof LdcInsnNode text && text.cst instanceof String
                && value.get(3) instanceof MethodInsnNode create && create.getOpcode() == Opcodes.INVOKESPECIAL
                && create.owner.equals(type.desc) && create.desc.equals("(Ljava/lang/String;)V");
    }

    private boolean isCallSites(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call && call.owner.equals(owner)
                && call.name.equals(GET_CALL_SITES) && call.desc.equals(CALL_SITES_DESCRIPTOR);
    }

    private static Integer integer(AbstractInsnNode instruction) {
        return switch (instruction) {
            case LdcInsnNode constant when constant.cst instanceof Integer number -> number;
            case IntInsnNode push when push.getOpcode() != Opcodes.NEWARRAY -> push.operand;
            case null -> null;
            default -> instruction.getOpcode() >= Opcodes.ICONST_0 && instruction.getOpcode() <= Opcodes.ICONST_5
                    ? instruction.getOpcode() - Opcodes.ICONST_0 : null;
        };
    }

    private static boolean hasOpcode(AbstractInsnNode instruction, int opcode) {
        return instruction != null && instruction.getOpcode() == opcode;
    }

    private static AbstractInsnNode first(MethodNode method) {
        AbstractInsnNode first = method.instructions.getFirst();
        return first == null || first.getOpcode() >= 0 ? first : next(first);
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
