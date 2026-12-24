package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Data flow inside one method: which strings can reach a return instruction or the arguments of a call.
 *
 * <p>Everything that is not a string constant, a concatenation, or the result of a call is {@link Unknown}. The method
 * is interpreted until the state at every label is stable, so assignments in loops are seen.
 */
final class StringFlow {

    sealed interface Source {
    }

    /** A constant, or the recipe of a concatenation with {@link ViewPattern#WILDCARD} for its variable parts. */
    record Text(String value) implements Source {
    }

    record Call(String owner, String name, String descriptor) implements Source {
    }

    enum Unknown implements Source {
        VALUE, NULL
    }

    /** A call and what can reach its arguments. */
    record CallSite(Call target, List<Set<Source>> arguments) {
    }

    record Result(Set<Source> returned, List<CallSite> calls) {
    }

    private record Value(Set<Source> sources, boolean wide) {
    }

    private static final class State {
        final List<Value> stack = new ArrayList<>();
        final Map<Integer, Set<Source>> locals = new TreeMap<>();

        State copy() {
            State copy = new State();
            copy.stack.addAll(stack);
            copy.locals.putAll(locals);
            return copy;
        }

        boolean merge(State other) {
            boolean changed = false;
            for (int i = 0; i < Math.min(stack.size(), other.stack.size()); i++) {
                Set<Source> union = union(stack.get(i).sources(), other.stack.get(i).sources());
                if (!union.equals(stack.get(i).sources())) {
                    stack.set(i, new Value(union, stack.get(i).wide()));
                    changed = true;
                }
            }
            for (Map.Entry<Integer, Set<Source>> local : other.locals.entrySet()) {
                Set<Source> before = locals.get(local.getKey());
                Set<Source> union = before == null ? local.getValue() : union(before, local.getValue());
                if (!union.equals(before)) {
                    locals.put(local.getKey(), union);
                    changed = true;
                }
            }
            return changed;
        }

        private static Set<Source> union(Set<Source> a, Set<Source> b) {
            if (a.containsAll(b)) {
                return a;
            }
            Set<Source> union = new HashSet<>(a);
            union.addAll(b);
            return union;
        }
    }

    private StringFlow() {
    }

    static Result analyze(byte[] classBytes, String method, String descriptor) {
        ClassReader reader = new ClassReader(classBytes);
        Map<Integer, State> atLabels = new HashMap<>();
        while (true) {
            Interpreter[] interpreter = new Interpreter[1];
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature,
                                                 String[] exceptions) {
                    if (!name.equals(method) || !desc.equals(descriptor)) {
                        return null;
                    }
                    interpreter[0] = new Interpreter(atLabels, access, desc);
                    return interpreter[0];
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (interpreter[0] == null) {
                return new Result(Set.of(Unknown.VALUE), List.of());
            }
            if (!interpreter[0].changed) {
                return new Result(interpreter[0].returned, interpreter[0].calls);
            }
        }
    }

    private static final class Interpreter extends MethodVisitor {

        final Set<Source> returned = new HashSet<>();
        final List<CallSite> calls = new ArrayList<>();
        boolean changed;

        private final Map<Integer, State> atLabels;
        private final Map<Label, Integer> labelNumbers = new HashMap<>();
        private final Set<Label> handlers = new HashSet<>();
        private State state = new State();
        private boolean reachable = true;

        Interpreter(Map<Integer, State> atLabels, int access, String descriptor) {
            super(Opcodes.ASM9);
            this.atLabels = atLabels;
            int slot = (access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
            for (Type argument : Type.getArgumentTypes(descriptor)) {
                state.locals.put(slot, Set.of(Unknown.VALUE));
                slot += argument.getSize();
            }
        }

        private Value pop() {
            return state.stack.isEmpty() ? new Value(Set.of(Unknown.VALUE), false) : state.stack.removeLast();
        }

        private void pop(int count) {
            for (int i = 0; i < count; i++) {
                pop();
            }
        }

        private void push(Source source, boolean wide) {
            state.stack.add(new Value(Set.of(source), wide));
        }

        private void push(boolean wide) {
            push(Unknown.VALUE, wide);
        }

        private void pushAll(Value... values) {
            state.stack.addAll(List.of(values));
        }

        /** Labels are new objects in every pass, but they appear in the same order. */
        private int number(Label label) {
            return labelNumbers.computeIfAbsent(label, ignored -> labelNumbers.size());
        }

        private void jump(Label label) {
            if (!reachable) {
                return;
            }
            State saved = atLabels.get(number(label));
            if (saved == null) {
                atLabels.put(number(label), state.copy());
                changed = true;
            } else if (saved.merge(state)) {
                changed = true;
            }
        }

        private void unreachable() {
            reachable = false;
            state = new State();
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            jump(handler);
            handlers.add(handler);
        }

        @Override
        public void visitLabel(Label label) {
            int number = number(label);
            if (handlers.contains(label)) {
                // A handler sees the locals of every instruction in its range. All stores were merged into it.
                State handler = atLabels.computeIfAbsent(number, ignored -> new State()).copy();
                handler.stack.clear();
                state = handler;
                push(false);
                reachable = true;
                return;
            }
            State saved = atLabels.get(number);
            if (saved != null) {
                if (reachable && saved.merge(state)) {
                    changed = true;
                }
                state = saved.copy();
                reachable = true;
            }
        }

        private void store(int variable, Set<Source> sources) {
            state.locals.put(variable, sources);
            if (!reachable) {
                return;
            }
            State locals = new State();
            locals.locals.put(variable, sources);
            for (Label handler : handlers) {
                if (atLabels.computeIfAbsent(number(handler), ignored -> new State()).merge(locals)) {
                    changed = true;
                }
            }
        }

        @Override
        public void visitInsn(int opcode) {
            switch (opcode) {
                case Opcodes.ACONST_NULL -> push(Unknown.NULL, false);
                case Opcodes.ICONST_M1, Opcodes.ICONST_0, Opcodes.ICONST_1, Opcodes.ICONST_2, Opcodes.ICONST_3,
                     Opcodes.ICONST_4, Opcodes.ICONST_5, Opcodes.FCONST_0, Opcodes.FCONST_1, Opcodes.FCONST_2 ->
                        push(false);
                case Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1 -> push(true);
                case Opcodes.IALOAD, Opcodes.FALOAD, Opcodes.AALOAD, Opcodes.BALOAD, Opcodes.CALOAD, Opcodes.SALOAD,
                     Opcodes.LCMP, Opcodes.FCMPL, Opcodes.FCMPG, Opcodes.DCMPL, Opcodes.DCMPG -> {
                    pop(2);
                    push(false);
                }
                case Opcodes.LALOAD, Opcodes.DALOAD -> {
                    pop(2);
                    push(true);
                }
                case Opcodes.IASTORE, Opcodes.LASTORE, Opcodes.FASTORE, Opcodes.DASTORE, Opcodes.AASTORE,
                     Opcodes.BASTORE, Opcodes.CASTORE, Opcodes.SASTORE -> pop(3);
                case Opcodes.POP, Opcodes.MONITORENTER, Opcodes.MONITOREXIT -> pop();
                case Opcodes.POP2 -> {
                    if (!pop().wide()) {
                        pop();
                    }
                }
                case Opcodes.DUP -> {
                    Value top = pop();
                    pushAll(top, top);
                }
                case Opcodes.DUP_X1 -> {
                    Value top = pop();
                    Value second = pop();
                    pushAll(top, second, top);
                }
                case Opcodes.DUP_X2 -> {
                    Value top = pop();
                    insertBelow(pop(), top);
                }
                case Opcodes.DUP2 -> {
                    Value top = pop();
                    if (top.wide()) {
                        pushAll(top, top);
                    } else {
                        Value second = pop();
                        pushAll(second, top, second, top);
                    }
                }
                case Opcodes.DUP2_X1 -> {
                    Value top = pop();
                    Value second = pop();
                    if (top.wide()) {
                        pushAll(top, second, top);
                    } else {
                        Value third = pop();
                        pushAll(second, top, third, second, top);
                    }
                }
                case Opcodes.DUP2_X2 -> {
                    Value top = pop();
                    if (top.wide()) {
                        insertBelow(pop(), top);
                    } else {
                        Value second = pop();
                        insertBelow(pop(), second, top);
                    }
                }
                case Opcodes.SWAP -> {
                    Value top = pop();
                    Value second = pop();
                    pushAll(top, second);
                }
                case Opcodes.IADD, Opcodes.LADD, Opcodes.FADD, Opcodes.DADD, Opcodes.ISUB, Opcodes.LSUB, Opcodes.FSUB,
                     Opcodes.DSUB, Opcodes.IMUL, Opcodes.LMUL, Opcodes.FMUL, Opcodes.DMUL, Opcodes.IDIV, Opcodes.LDIV,
                     Opcodes.FDIV, Opcodes.DDIV, Opcodes.IREM, Opcodes.LREM, Opcodes.FREM, Opcodes.DREM, Opcodes.ISHL,
                     Opcodes.LSHL, Opcodes.ISHR, Opcodes.LSHR, Opcodes.IUSHR, Opcodes.LUSHR, Opcodes.IAND,
                     Opcodes.LAND, Opcodes.IOR, Opcodes.LOR, Opcodes.IXOR, Opcodes.LXOR -> {
                    pop();
                    push(pop().wide());
                }
                case Opcodes.I2L, Opcodes.I2D, Opcodes.F2L, Opcodes.F2D, Opcodes.L2D, Opcodes.D2L -> {
                    pop();
                    push(true);
                }
                case Opcodes.L2I, Opcodes.L2F, Opcodes.D2I, Opcodes.D2F, Opcodes.ARRAYLENGTH -> {
                    pop();
                    push(false);
                }
                case Opcodes.ARETURN -> {
                    returned.addAll(pop().sources());
                    unreachable();
                }
                case Opcodes.IRETURN, Opcodes.LRETURN, Opcodes.FRETURN, Opcodes.DRETURN, Opcodes.RETURN,
                     Opcodes.ATHROW -> unreachable();
                default -> {
                    // NOP, negations, and conversions that keep the size
                }
            }
        }

        /** Completes a DUP*_X2: {@code below} is the first value under the duplicated ones, maybe half of a pair. */
        private void insertBelow(Value below, Value... duplicated) {
            if (below.wide()) {
                pushAll(duplicated);
                pushAll(below);
            } else {
                Value next = pop();
                pushAll(duplicated);
                pushAll(next, below);
            }
            pushAll(duplicated);
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            if (opcode == Opcodes.NEWARRAY) {
                pop();
            }
            push(false);
        }

        @Override
        public void visitVarInsn(int opcode, int variable) {
            switch (opcode) {
                case Opcodes.ILOAD, Opcodes.FLOAD -> push(false);
                case Opcodes.LLOAD, Opcodes.DLOAD -> push(true);
                case Opcodes.ALOAD -> state.stack.add(
                        new Value(state.locals.getOrDefault(variable, Set.of(Unknown.VALUE)), false));
                case Opcodes.RET -> unreachable();
                default -> store(variable, pop().sources());
            }
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (opcode == Opcodes.ANEWARRAY || opcode == Opcodes.INSTANCEOF) {
                pop();
            }
            if (opcode != Opcodes.CHECKCAST) {
                push(false);
            }
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (opcode != Opcodes.GETSTATIC) {
                pop();
            }
            if (opcode == Opcodes.PUTFIELD) {
                pop();
            }
            if (opcode == Opcodes.GETSTATIC || opcode == Opcodes.GETFIELD) {
                push(Type.getType(descriptor).getSize() == 2);
            }
        }

        private List<Set<Source>> popArguments(String descriptor) {
            List<Set<Source>> arguments = new ArrayList<>();
            for (int i = Type.getArgumentCount(descriptor); i > 0; i--) {
                arguments.addFirst(pop().sources());
            }
            return arguments;
        }

        private void pushResult(String descriptor, Source source) {
            int size = Type.getReturnType(descriptor).getSize();
            if (size > 0) {
                push(source, size == 2);
            }
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            List<Set<Source>> arguments = popArguments(descriptor);
            if (opcode != Opcodes.INVOKESTATIC) {
                pop();
            }
            Call call = new Call(owner, name, descriptor);
            calls.add(new CallSite(call, arguments));
            pushResult(descriptor, call);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            popArguments(descriptor);
            String recipe = concatenation(name, descriptor, bootstrap, arguments);
            pushResult(descriptor, recipe == null ? Unknown.VALUE : new Text(recipe));
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            switch (opcode) {
                case Opcodes.GOTO -> {
                    jump(label);
                    unreachable();
                }
                case Opcodes.JSR -> {
                    push(false);
                    jump(label);
                    pop();
                }
                case Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPLT, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPGT,
                     Opcodes.IF_ICMPLE, Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE -> {
                    pop(2);
                    jump(label);
                }
                default -> {
                    pop();
                    jump(label);
                }
            }
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            visitLookupSwitchInsn(dflt, null, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            pop();
            jump(dflt);
            for (Label label : labels) {
                jump(label);
            }
            unreachable();
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (value instanceof String text) {
                push(new Text(text), false);
            } else {
                push(value instanceof Long || value instanceof Double
                        || value instanceof ConstantDynamic dynamic && dynamic.getSize() == 2);
            }
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
            pop(dimensions);
            push(false);
        }
    }

    /** The recipe with constants filled in, or {@code null} if this is not a string concatenation. */
    static String concatenation(String name, String descriptor, Handle bootstrap, Object... arguments) {
        if (!bootstrap.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
            return null;
        }
        if (!name.equals("makeConcatWithConstants") || arguments.length == 0
                || !(arguments[0] instanceof String recipe)) {
            return String.valueOf(ViewPattern.WILDCARD).repeat(Type.getArgumentCount(descriptor));
        }
        StringBuilder text = new StringBuilder();
        int constant = 1;
        for (char c : recipe.toCharArray()) {
            text.append(c == '\u0002' && constant < arguments.length ? arguments[constant++].toString()
                    : String.valueOf(c));
        }
        return text.toString();
    }
}
