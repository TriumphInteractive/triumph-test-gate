package com.triumphinteractive.testgate.core.graph;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Names of methods that a class calls without a typed reference to the method. Groovy looks for them when the call runs,
 * and also finds private methods of other classes.
 *
 * @param others called on another object, or on one that the code does not show
 * @param own    called on the object itself
 */
record DynamicCalls(Set<String> others, Set<String> own) {

    private static final Pattern NAME = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*");

    static DynamicCalls of(ClassNode node, GroovyTables tables) {
        Set<String> own = new HashSet<>();
        Set<String> others = CallsByName.names(node, tables, text -> NAME.matcher(text).matches());
        String self = "L" + node.name + ";";
        for (MethodNode method : node.methods) {
            // The names that the compiler numbered. The table has an unknown form if its names are missing.
            boolean unknownTable = tables.names().isEmpty() && GroovyTables.isNameTable(method.name, method.desc);
            for (AbstractInsnNode instruction : method.instructions) {
                if (unknownTable && instruction instanceof LdcInsnNode constant && constant.cst instanceof String name) {
                    others.add(name);
                } else if (instruction instanceof InvokeDynamicInsnNode call && call.name.equals("invoke")
                        && call.bsm.getOwner().startsWith("org/codehaus/groovy/")
                        && call.bsmArgs.length > 0 && call.bsmArgs[0] instanceof String name) {
                    Type[] types = Type.getArgumentTypes(call.desc);
                    (types.length > 0 && types[0].getDescriptor().equals(self) ? own : others).add(name);
                }
            }
        }
        if (!tables.names().isEmpty() && !ClassicCalls.addNames(node, tables, others, own)) {
            others.addAll(tables.names().values());
        }
        return new DynamicCalls(others, own);
    }

    /**
     * The names that can be of a method of a class that the caller does not show. A call on the object itself is one if
     * no class of the same source declares the method: then a superclass has it, or the delegate of a closure.
     */
    static SortedSet<String> names(Collection<ScannedClass> types) {
        Map<String, Set<String>> declared = new HashMap<>();
        for (ScannedClass type : types) {
            Set<String> names = declared.computeIfAbsent(unit(type.name), key -> new HashSet<>());
            type.methods.forEach(method -> names.add(method.name()));
        }
        SortedSet<String> result = new TreeSet<>();
        for (ScannedClass type : types) {
            result.addAll(type.dynamicCalls.others());
            Set<String> known = declared.get(unit(type.name));
            type.dynamicCalls.own().stream().filter(name -> !known.contains(name)).forEach(result::add);
        }
        return result;
    }

    private static String unit(String type) {
        int nested = type.indexOf('$', type.lastIndexOf('/') + 2);
        return nested < 0 ? type : type.substring(0, nested);
    }
}
