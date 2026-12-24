package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.jacoco.core.instr.Instrumenter;
import org.jacoco.core.runtime.InjectedClassRuntime;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodTooLargeException;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Uses the instrumentation of the JaCoCo agent, with the same way to get the probes as on current JVMs. */
class ClassComparisonTest {

    private final Instrumenter jacoco = new Instrumenter(new InjectedClassRuntime(Object.class, "$JaCoCo"));

    @Test
    void theProbesOfJacocoAreNoDifference() throws Exception {
        List<String> different = new ArrayList<>();
        int probed = 0;
        int oldInterfaces = 0;
        for (byte[] classFile : classes()) {
            byte[] loaded;
            try {
                loaded = jacoco.instrument(classFile, "class");
            } catch (IOException e) {
                assertInstanceOf(MethodTooLargeException.class, e.getCause());
                continue;
            }
            if (!ClassComparison.sameApartFromProbes(classFile, loaded)) {
                different.add(new ClassReader(classFile).getClassName());
            }
            probed += EntryInstrumenter.methods(classFile).isEmpty() ? 0 : 1;
            ClassReader reader = new ClassReader(classFile);
            if (reader.readUnsignedShort(6) < Opcodes.V1_8 && (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0
                    && !EntryInstrumenter.methods(classFile).isEmpty()) {
                oldInterfaces++;
            }
        }
        assertEquals(List.of(), different);
        assertTrue(oldInterfaces > 10, "Too few interfaces from before Java 8 for a statement: " + oldInterfaces);
        assertTrue(probed > 1000, "Too few classes for a statement: " + probed);
    }

    /** In class files of Java 8, the probes are in a field, and an interface may get an initializer for it. */
    @Test
    void theProbesInClassFilesOfJava8AreNoDifference() throws Exception {
        for (String name : List.of("WithDefault", "WithInitializer", "Color")) {
            ClassNode type = new ClassNode();
            new ClassReader(Files.readAllBytes(samples("BranchesTest$" + name + ".class").getFirst())).accept(type, 0);
            type.version = Opcodes.V1_8;
            byte[] classFile = write(type);
            ClassNode loaded = new ClassNode();
            new ClassReader(jacoco.instrument(classFile, "class")).accept(loaded, 0);
            assertTrue(loaded.fields.stream().anyMatch(field -> field.name.equals("$jacocoData")), name);
            assertTrue(ClassComparison.sameApartFromProbes(classFile, write(loaded)), name);

            method(loaded, "<clinit>").instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "sample/Marks", "x",
                    "()V"));
            assertFalse(ClassComparison.sameApartFromProbes(classFile, write(loaded)), name);
        }
    }

    /** Changes each instruction of a class with all kinds of control flow, one at a time, below the probes. */
    @Test
    void everyChangedInstructionIsADifference() throws Exception {
        int changes = 0;
        for (Path file : samples("BranchesTest")) {
            byte[] classFile = Files.readAllBytes(file);
            for (int i = 0; ; i++) {
                byte[] changed = change(classFile, i);
                if (changed == null) {
                    break;
                }
                if (changed.length == 0) {
                    continue;
                }
                changes++;
                String place = file.getFileName() + " instruction " + i;
                assertFalse(ClassComparison.sameApartFromProbes(classFile, changed), place);
                assertFalse(ClassComparison.sameApartFromProbes(classFile, probed(changed)), place);
            }
        }
        assertTrue(changes > 300, "Too few changes for a statement: " + changes);
    }

    @Test
    void changesOutsideOfInstructionsAreDifferences() throws Exception {
        byte[] classFile = Files.readAllBytes(samples("BranchesTest.class").getFirst());
        List<Consumer<ClassNode>> changes = List.of(
                type -> type.superName = "java/lang/Thread",
                type -> type.interfaces.add("java/lang/Runnable"),
                type -> type.access ^= Opcodes.ACC_FINAL,
                type -> type.visitField(Opcodes.ACC_PRIVATE, "other", "I", null, null),
                type -> type.visitAnnotation("Ljava/lang/Deprecated;", true),
                type -> type.methods.removeLast(),
                type -> type.methods.getLast().access ^= Opcodes.ACC_SYNCHRONIZED,
                type -> method(type, "describe").tryCatchBlocks.removeFirst(),
                type -> method(type, "describe").tryCatchBlocks.getFirst().type = "java/lang/Error");
        for (int i = 0; i < changes.size(); i++) {
            ClassNode type = new ClassNode();
            new ClassReader(classFile).accept(type, 0);
            assertTrue(ClassComparison.sameApartFromProbes(classFile, write(type)));
            changes.get(i).accept(type);
            byte[] changed = write(type);
            assertFalse(ClassComparison.sameApartFromProbes(classFile, changed), "change " + i);
            assertFalse(ClassComparison.sameApartFromProbes(classFile, jacoco.instrument(changed, "class")), "change " + i);
        }
    }

    /** The name of a member of JaCoCo is no licence to run other code. */
    @Test
    void aMemberThatOnlyLooksLikeJacocoIsADifference() throws Exception {
        byte[] classFile = Files.readAllBytes(samples("BranchesTest.class").getFirst());
        ClassNode type = new ClassNode();
        new ClassReader(jacoco.instrument(classFile, "class")).accept(type, 0);
        method(type, "$jacocoInit").instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "sample/Marks", "x",
                    "()V"));
        assertFalse(ClassComparison.sameApartFromProbes(classFile, write(type)));
    }

    /** Unchanged if JaCoCo rejects the class, because a missing instruction can leave the stack wrong. */
    private byte[] probed(byte[] classFile) {
        try {
            return jacoco.instrument(classFile, "class");
        } catch (IOException e) {
            return classFile;
        }
    }

    /** Code before that of the class file is a difference, however little it seems to do, with and without probes. */
    @Test
    void codeBeforeTheOriginalCodeIsADifference() throws Exception {
        byte[] classFile = Files.readAllBytes(samples("BranchesTest.class").getFirst());
        List<Supplier<List<AbstractInsnNode>>> prefixes = List.of(
                () -> List.of(new LdcInsnNode("bad"), new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Integer",
                        "valueOf", "(Ljava/lang/String;)Ljava/lang/Integer;")),
                () -> List.of(new InsnNode(Opcodes.ICONST_3), new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")),
                () -> List.of(new InsnNode(Opcodes.ACONST_NULL)),
                () -> List.of(new InsnNode(Opcodes.ICONST_M1), new IntInsnNode(Opcodes.NEWARRAY, Opcodes.T_BOOLEAN)),
                () -> List.of(new FieldInsnNode(Opcodes.GETSTATIC, "java/lang/Other", "data", "Ljava/lang/Object;")));
        for (int i = 0; i < prefixes.size(); i++) {
            for (boolean probed : new boolean[] {false, true}) {
                ClassNode type = new ClassNode();
                new ClassReader(probed ? jacoco.instrument(classFile, "class") : classFile).accept(type, 0);
                MethodNode method = method(type, "loops");
                InsnList prefix = new InsnList();
                prefixes.get(i).get().forEach(prefix::add);
                // The first free variable, where the probes would be, and all others behind it.
                prefix.add(new VarInsnNode(Opcodes.ASTORE, 1));
                for (AbstractInsnNode node : method.instructions) {
                    if (!probed && node instanceof VarInsnNode x && x.var > 0) {
                        x.var++;
                    } else if (!probed && node instanceof IincInsnNode x && x.var > 0) {
                        x.var++;
                    }
                }
                method.instructions.insert(prefix);
                assertFalse(ClassComparison.sameApartFromProbes(classFile, write(type)), "prefix " + i + " " + probed);
            }
        }
    }

    /** Changes each instruction of the probes and of the members of JaCoCo, one at a time. */
    @Test
    void everyChangedInstructionOfAProbeIsADifference() throws Exception {
        for (String name : List.of("WithDefault", "WithInitializer", "OnlyInitializer", "Color")) {
            for (int version : new int[] {Opcodes.V1_8, Opcodes.V21}) {
                ClassNode type = new ClassNode();
                new ClassReader(Files.readAllBytes(samples("BranchesTest$" + name + ".class").getFirst())).accept(type, 0);
                type.version = version;
                byte[] classFile = write(type);
                byte[] loaded = jacoco.instrument(classFile, "class");
                assertTrue(ClassComparison.sameApartFromProbes(classFile, loaded), name);
                for (int i = 0; ; i++) {
                    byte[] changed = change(loaded, i);
                    if (changed == null) {
                        break;
                    }
                    if (changed.length > 0) {
                        assertFalse(ClassComparison.sameApartFromProbes(classFile, changed), name + " " + version + " " + i);
                    }
                }
            }
        }
    }

    private static MethodNode method(ClassNode type, String name) {
        return type.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
    }

    /** Null after the last instruction, and an empty array if the instruction has no variant that is simple to make. */
    private static byte[] change(byte[] classFile, int index) {
        ClassNode type = new ClassNode();
        new ClassReader(classFile).accept(type, 0);
        int first = 0;
        for (MethodNode method : type.methods) {
            if (index < first + method.instructions.size()) {
                return change(method, method.instructions.get(index - first)) ? write(type) : new byte[0];
            }
            first += method.instructions.size();
        }
        return null;
    }

    private static boolean change(MethodNode method, AbstractInsnNode node) {
        switch (node) {
            case VarInsnNode x -> x.var++;
            case IincInsnNode x -> x.incr++;
            case IntInsnNode x when x.getOpcode() != Opcodes.NEWARRAY -> x.operand++;
            case TypeInsnNode x -> x.desc = "java/lang/Other";
            case FieldInsnNode x -> x.name += "Other";
            case MethodInsnNode x -> x.owner = "java/lang/Other";
            case InvokeDynamicInsnNode x -> x.name += "Other";
            case LdcInsnNode x -> x.cst = "other";
            case TableSwitchInsnNode x -> {
                x.min--;
                x.max--;
            }
            case LookupSwitchInsnNode x -> x.keys.set(0, x.keys.getFirst() - 1);
            case JumpInsnNode x when x.getOpcode() >= Opcodes.IFNULL -> x.setOpcode(x.getOpcode() ^ 1);
            case JumpInsnNode x when x.getOpcode() != Opcodes.GOTO -> x.setOpcode((x.getOpcode() + 1 ^ 1) - 1);
            case InsnNode x when x.getOpcode() == Opcodes.ATHROW ->
                method.instructions.set(x, new InsnNode(Opcodes.RETURN));
            case InsnNode x when x.getOpcode() >= Opcodes.IRETURN && x.getOpcode() <= Opcodes.RETURN ->
                method.instructions.set(x, new InsnNode(Opcodes.ATHROW));
            case InsnNode x when x.getOpcode() != Opcodes.NOP -> method.instructions.set(x, new InsnNode(Opcodes.NOP));
            default -> {
                return false;
            }
        }
        return true;
    }

    private static byte[] write(ClassNode type) {
        ClassWriter writer = new ClassWriter(0);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static List<Path> samples(String prefix) throws Exception {
        List<Path> result = new ArrayList<>();
        for (String root : System.getProperty("sample.classes").split(File.pathSeparator)) {
            Path directory = Path.of(root, "sample");
            if (Files.isDirectory(directory)) {
                try (Stream<Path> files = Files.list(directory)) {
                    files.filter(file -> file.getFileName().toString().startsWith(prefix)).forEach(result::add);
                }
            }
        }
        assertFalse(result.isEmpty());
        return result;
    }

    /** The samples, and the libraries that they use: of several compilers and class file versions. */
    private static List<byte[]> classes() throws Exception {
        List<byte[]> result = new ArrayList<>();
        for (Path file : samples("")) {
            result.add(Files.readAllBytes(file));
        }
        for (String library : System.getProperty("sample.libraries").split(File.pathSeparator)) {
            if (!library.endsWith(".jar")) {
                continue;
            }
            try (JarFile jar = new JarFile(library)) {
                for (var entry : (Iterable<JarEntry>) jar.stream()::iterator) {
                    if (entry.getName().endsWith(".class") && !entry.getName().endsWith("-info.class")) {
                        try (var in = jar.getInputStream(entry); var out = new ByteArrayOutputStream()) {
                            in.transferTo(out);
                            result.add(out.toByteArray());
                        }
                    }
                }
            }
        }
        return result;
    }
}
