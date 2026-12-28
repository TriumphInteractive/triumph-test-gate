package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.lang.invoke.LambdaMetafactory;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Function;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.RecordComponentNode;

/** Everything the graph needs from one class file. */
final class ScannedClass {

    /** A method that is not synthetic. */
    record Method(int access, String name, String descriptor, List<String> annotations) {
    }

    private static final int API = Opcodes.ASM9;
    private static final int MAGIC = 0xCAFEBABE;

    final Path file;
    private final byte[] cached;
    private final String fileDigest;
    final String name;
    final String sourceName;
    final int access;
    /** {@code null} for a module descriptor and for {@code java.lang.Object}. */
    final String superName;
    final List<String> interfaces;
    /** Internal names on the class itself. */
    final List<String> classAnnotations = new ArrayList<>();
    final List<String> fieldAnnotations = new ArrayList<>();
    final List<Method> methods = new ArrayList<>();
    /** Internal name of the class that declares this member class, else {@code null}. */
    final String outerName;
    final boolean localOrAnonymous;
    /** Meaningful for member classes only. */
    final boolean staticMember;
    final boolean privateMember;
    final boolean plainConstructor;
    final Set<String> localCalls;
    final List<String> memberClasses = new ArrayList<>();

    final String shapeDigest;
    final String concreteShapeDigest;
    private final Set<String> annotationValues;
    private final String ownMemberDigest;
    private String memberDigest;
    final SortedMap<String, String> methodDigests;
    final SortedSet<String> annotations = new TreeSet<>();
    final SortedSet<String> fields = new TreeSet<>();
    final SortedSet<String> suiteMembers = new TreeSet<>();
    final SortedSet<String> spockFeatures = new TreeSet<>();
    final SortedSet<String> uses;
    final SortedSet<String> nest;
    final SortedSet<String> strings;
    /** Types that lambdas, method references, and coerced closures of this class implement. */
    final SortedSet<String> implemented;
    /** A typed call or a method reference lists the classes of a package, see {@link ClassReaders}. */
    final boolean listsClasses;
    /** See {@link ResourcePatterns}. */
    final boolean findsOtherFilesOnly;
    /** A call or a method reference looks at the members of a type, see {@link TypeInspectors}. */
    final boolean inspectsTypes;
    final boolean listsNestedTypes;
    /** Names by which the class may call such a method without a typed reference to it. */
    final SortedSet<String> listingNames;
    /** A call or a method reference starts another process, see {@link ProcessStarters}. */
    final boolean startsProcess;
    /** Names by which the class may do so without a known receiver. */
    final SortedSet<String> processNames;
    final DynamicCalls dynamicCalls;

    private ScannedClass(Path file, ClassNode node, References references, byte[] bytes, Budget budget) {
        this.file = file;
        this.cached = budget != null && budget.reserve(bytes.length) ? bytes : null;
        this.fileDigest = budget != null && cached == null ? Digests.sha256(bytes) : null;
        this.name = node.name;
        this.sourceName = node.sourceFile;
        this.superName = node.superName;
        this.interfaces = List.copyOf(node.interfaces);

        InnerClassNode self = null;
        for (InnerClassNode inner : node.innerClasses) {
            if (inner.name.equals(name)) {
                self = inner;
            } else if (name.equals(inner.outerName)) {
                memberClasses.add(inner.name);
            }
        }
        this.access = node.access;
        this.outerName = self == null ? null : self.outerName;
        this.localOrAnonymous = node.outerClass != null || (self != null && self.outerName == null);
        this.staticMember = self != null && (self.access & Opcodes.ACC_STATIC) != 0;

        addNames(classAnnotations, node.visibleAnnotations, node.invisibleAnnotations);
        annotations.addAll(classAnnotations);
        if (node.visibleAnnotations != null) {
            node.visibleAnnotations.forEach(this::readSuiteMembers);
        }
        addNames(annotations, node.visibleTypeAnnotations, node.invisibleTypeAnnotations);
        if (node.recordComponents != null) {
            for (RecordComponentNode component : node.recordComponents) {
                addNames(annotations, component.visibleAnnotations, component.invisibleAnnotations,
                        component.visibleTypeAnnotations, component.invisibleTypeAnnotations);
            }
        }
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_SYNTHETIC) == 0) {
                fields.add(field.name);
            }
            addNames(fieldAnnotations, field.visibleAnnotations, field.invisibleAnnotations);
            addNames(annotations, field.visibleTypeAnnotations, field.invisibleTypeAnnotations);
        }
        annotations.addAll(fieldAnnotations);
        for (MethodNode method : node.methods) {
            List<String> own = new ArrayList<>();
            addNames(own, method.visibleAnnotations, method.invisibleAnnotations);
            annotations.addAll(own);
            if (method.visibleAnnotations != null) {
                for (AnnotationNode annotation : method.visibleAnnotations) {
                    if ("Lorg/spockframework/runtime/model/FeatureMetadata;".equals(annotation.desc)) {
                        for (int i = 0; i < annotation.values.size(); i += 2) {
                            if ("name".equals(annotation.values.get(i))) {
                                spockFeatures.add((String) annotation.values.get(i + 1));
                            }
                        }
                    }
                }
            }
            addNames(annotations, method.visibleTypeAnnotations, method.invisibleTypeAnnotations);
            addParameterNames(method.visibleParameterAnnotations);
            addParameterNames(method.invisibleParameterAnnotations);
            if ((method.access & Opcodes.ACC_SYNTHETIC) == 0) {
                methods.add(new Method(method.access, method.name, method.desc, own));
            }
        }

        ClassDigests digests = new ClassDigests(node);
        this.shapeDigest = digests.shape(access);
        this.concreteShapeDigest = (access & Opcodes.ACC_ABSTRACT) == 0 ? null
                : digests.shape(access & ~Opcodes.ACC_ABSTRACT);
        this.ownMemberDigest = digests.members();
        this.memberDigest = ownMemberDigest;
        this.annotationValues = digests.annotationValues();
        this.methodDigests = digests.methods();
        this.uses = references.uses;
        this.nest = references.nest;
        this.strings = references.strings;
        this.implemented = references.implemented;
        this.listsClasses = references.listsClasses;
        this.findsOtherFilesOnly = ResourcePatterns.onlyOtherFiles(node, references.resolverMentions);
        this.inspectsTypes = references.inspectsTypes;
        this.listsNestedTypes = references.listsNestedTypes;
        this.listingNames = references.listingNames;
        GroovyTables tables = new GroovyTables(node);
        boolean startsProcess = references.startsProcess;
        references.processNames.addAll(CallsByName.names(node, tables, ProcessStarters::mayBeStart,
                SpockNames.withoutStart(node, tables, ProcessStarters::mayBeStart)));
        if (tables.names().isEmpty()) {
            // The table has an unknown form, if there is one.
            references.processNames.addAll(references.callSiteNames);
        } else {
            startsProcess |= ClassicCalls.anyMatch(node, tables, ProcessStarters::mayBeStart,
                    ProcessStarters::isDynamicStart);
        }
        startsProcess |= references.dynamicStart && ProcessStarters.hasDynamicStart(node);
        this.startsProcess = startsProcess;
        this.dynamicCalls = DynamicCalls.of(node, tables);
        this.processNames = references.processNames;
        this.privateMember = LocalTestDouble.privateMember(node, self);
        this.plainConstructor = LocalTestDouble.plainConstructor(node, outerName);
        this.localCalls = LocalTestDouble.calls(node, this);
    }

    /** What reflection shows of the members, see {@link ClassInfo#memberDigest}. */
    String memberDigest() {
        return memberDigest;
    }

    /**
     * Whoever reads an annotation gets the class of a closure in it, without running or listing anything. So the members
     * of that class count as members of this one.
     *
     * @param sameOutput gives the class with a name from the same output directory, or {@code null}
     */
    void addClosuresOfAnnotations(Function<String, ScannedClass> sameOutput) {
        for (String value : new TreeSet<>(annotationValues)) {
            ScannedClass closure = sameOutput.apply(value);
            if (closure != null && "groovy/lang/Closure".equals(closure.superName)) {
                memberDigest = Digests.sha256(memberDigest + value + closure.ownMemberDigest);
            }
        }
    }

    /** One byte budget shared by all parallel readers and all class directories of a build. */
    static final class Budget {
        private int remaining;

        Budget(int bytes) {
            remaining = bytes;
        }

        private synchronized boolean reserve(int bytes) {
            if (bytes > remaining) {
                return false;
            }
            remaining -= bytes;
            return true;
        }
    }

    byte[] classBytes() throws IOException {
        if (cached != null) {
            return cached.clone();
        }
        byte[] bytes = Files.readAllBytes(file);
        if (!Digests.sha256(bytes).equals(fileDigest)) {
            throw new IOException("Class changed during graph creation: " + file);
        }
        return bytes;
    }

    /** @throws IOException also if the file is not a valid class file */
    static ScannedClass read(Path file, Budget budget) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length < 8 || ByteBuffer.wrap(bytes).getInt() != MAGIC) {
            throw new IOException("Not a class file: " + file);
        }
        try {
            ClassNode node = new ClassNode(API);
            References references = new References();
            // Frames only repeat inferred types.
            new ClassReader(bytes).accept(new Scanner(node, references), ClassReader.SKIP_FRAMES);
            return new ScannedClass(file, node, references, bytes, budget);
        } catch (RuntimeException e) {
            throw new IOException("Cannot read class file " + file + ": " + e, e);
        }
    }

    /** Keep explicit class selectors separate from a tag, a filter or another reference to the member. */
    private void readSuiteMembers(AnnotationNode annotation) {
        if (annotation.values == null || !("Lorg/junit/platform/suite/api/SelectClasses;".equals(annotation.desc)
                || "Lorg/junit/runners/Suite$SuiteClasses;".equals(annotation.desc))) {
            return;
        }
        for (int i = 1; i < annotation.values.size(); i += 2) {
            if (annotation.values.get(i) instanceof List<?> members) {
                for (Object member : members) {
                    if (member instanceof Type type) {
                        suiteMembers.add(type.getInternalName());
                    } else if (member instanceof String name) {
                        suiteMembers.add(name.replace('.', '/'));
                    }
                }
            }
        }
    }

    @SafeVarargs
    private static void addNames(Collection<String> names, List<? extends AnnotationNode>... groups) {
        for (List<? extends AnnotationNode> group : groups) {
            if (group != null) {
                group.forEach(annotation -> names.add(annotation.desc.substring(1, annotation.desc.length() - 1)));
            }
        }
    }

    private void addParameterNames(List<AnnotationNode>[] parameters) {
        if (parameters != null) {
            for (List<AnnotationNode> parameter : parameters) {
                addNames(annotations, parameter);
            }
        }
    }

    /** Collects names while the remapper visits every typed reference of a class. It renames nothing. */
    private static final class References extends Remapper {

        private final SortedSet<String> uses = new TreeSet<>();
        private final SortedSet<String> nest = new TreeSet<>();
        private final SortedSet<String> strings = new TreeSet<>();
        private final SortedSet<String> implemented = new TreeSet<>();
        private final SortedSet<String> listingNames = new TreeSet<>();
        private final SortedSet<String> processNames = new TreeSet<>();
        /** The same names in the tables of the classic call sites of Groovy. */
        private final Set<String> callSiteNames = new HashSet<>();
        private boolean listsClasses;
        private boolean inspectsTypes;
        private boolean listsNestedTypes;
        private boolean startsProcess;
        /** A dynamic call has such a name. */
        private boolean dynamicStart;
        /** Of {@link ResourcePatterns#RESOLVER}, as a type or as a text. */
        private int resolverMentions;

        References() {
            super(API);
        }

        @Override
        public String map(String internalName) {
            uses.add(internalName);
            if (internalName.equals(ResourcePatterns.RESOLVER)) {
                resolverMentions++;
            }
            return internalName;
        }

        @Override
        public Object mapValue(Object value) {
            if (value instanceof String string) {
                strings.add(string);
                if (string.replace('.', '/').contains(ResourcePatterns.RESOLVER)) {
                    resolverMentions++;
                }
                inspectsTypes |= TypeInspectors.isInspectionName(string);
                listsNestedTypes |= TypeInspectors.isNestedListing(string);
                if (ClassReaders.mayBeListing(string)) {
                    listingNames.add(string);
                }
            }
            return super.mapValue(value);
        }

        /**
         * Every way in which bytecode names a method with its owner comes through here: a call, a method reference,
         * a method handle as a constant, and the bootstrap method of a dynamic call or constant with its arguments.
         * So do the methods that the class declares, for which the scanner gives no owner.
         */
        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            listsClasses |= owner != null && ClassReaders.isListing(owner, name);
            inspectsTypes |= owner != null && TypeInspectors.isInspection(owner, name);
            listsNestedTypes |= owner != null && TypeInspectors.isNestedListing(name);
            startsProcess |= owner != null && ProcessStarters.isStart(owner, name);
            return name;
        }

        /**
         * The name of a method that is called without a typed reference: by reflection, by a dynamic call of Groovy, or
         * by a method pointer of Groovy.
         */
        void addCallName(String name) {
            inspectsTypes |= TypeInspectors.isInspectionName(name);
            listsNestedTypes |= TypeInspectors.isNestedListing(name);
            if (ClassReaders.mayBeListing(name)) {
                listingNames.add(name);
            }
            if (ProcessStarters.mayBeStart(name)) {
                callSiteNames.add(name);
            }
        }

        /** A call through {@code invokedynamic}. Its receiver and arguments say whether it can start a process. */
        void addDynamicCall(String name) {
            if (!ProcessStarters.mayBeStart(name)) {
                addCallName(name);
            } else {
                dynamicStart = true;
            }
        }
    }

    private static final class Scanner extends ClassRemapper {

        private final References references;
        private String name;

        Scanner(ClassNode node, References references) {
            super(API, node, references);
            this.references = references;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            this.name = name;
            // The signature repeats the supertypes, which are not uses. Its type arguments are.
            References header = new References();
            header.mapSignature(signature, false);
            if (superName != null) {
                header.uses.remove(superName);
            }
            header.uses.removeAll(Set.of(interfaces));
            references.uses.addAll(header.uses);
            references.resolverMentions += header.resolverMentions;
            cv.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public void visitNestHost(String nestHost) {
            references.nest.add(nestHost);
            cv.visitNestHost(nestHost);
        }

        @Override
        public void visitNestMember(String nestMember) {
            references.nest.add(nestMember);
            cv.visitNestMember(nestMember);
        }

        @Override
        public void visitPermittedSubclass(String permittedSubclass) {
            // The dispatch node leads from the users of a sealed type to its subtypes. An edge would join siblings.
            cv.visitPermittedSubclass(permittedSubclass);
        }

        @Override
        public void visitOuterClass(String owner, String methodName, String methodDescriptor) {
            references.nest.add(owner);
            cv.visitOuterClass(owner, methodName, methodDescriptor);
        }

        @Override
        public void visitInnerClass(String innerName, String outerName, String simpleName, int access) {
            // The attribute lists every nested class that the constant pool mentions. Only direct relations count.
            if (innerName.equals(name) && outerName != null) {
                references.nest.add(outerName);
            } else if (name.equals(outerName)) {
                references.nest.add(innerName);
            }
            cv.visitInnerClass(innerName, outerName, simpleName, access);
        }

        @Override
        public MethodVisitor visitMethod(int access, String methodName, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor visitor = super.visitMethod(access, methodName, descriptor, signature, exceptions);
            ((MethodScanner) visitor).callNames = GroovyTables.isNameTable(methodName, descriptor);
            return visitor;
        }

        @Override
        protected MethodVisitor createMethodRemapper(MethodVisitor visitor) {
            return new MethodScanner(visitor, references);
        }
    }

    private static final class MethodScanner extends MethodRemapper {

        private final References references;
        /** Operand of a coercion with {@code as}: the last constant if it is a class, else {@code null}. */
        private Type lastType;
        /** The strings of this method are names of dynamic calls, never class names. */
        private boolean callNames;

        MethodScanner(MethodVisitor visitor, References references) {
            super(API, visitor, references);
            this.references = references;
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (callNames) {
                if (value instanceof String call) {
                    references.addCallName(call);
                }
                mv.visitLdcInsn(value);
            } else {
                super.visitLdcInsn(value);
            }
            lastType = value instanceof Type type && type.getSort() == Type.OBJECT ? type : null;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (opcode == Opcodes.INVOKESPECIAL) {
                references.mapMethodName(owner, name, descriptor);
                // A call of a constructor or of a super method. The former has a NEW instruction, which is the use.
                references.mapMethodDesc(descriptor);
                mv.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            } else {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            }
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            String implemented = Type.getReturnType(descriptor).getDescriptor();
            if (bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory")) {
                addImplemented(implemented);
                if (bootstrap.getName().equals("altMetafactory")
                        && ((Integer) arguments[3] & LambdaMetafactory.FLAG_MARKERS) != 0) {
                    int count = (Integer) arguments[4];
                    for (int i = 0; i < count; i++) {
                        addImplemented(((Type) arguments[5 + i]).getDescriptor());
                    }
                }
            }
            if (bootstrap.getOwner().startsWith("org/codehaus/groovy/")) {
                // Only where the static type of the operand is Closure: casts of other values create nothing.
                if (name.equals("cast") && descriptor.startsWith("(Lgroovy/lang/Closure;)")) {
                    addImplemented(implemented);
                } else if (lastType != null && descriptor.startsWith("(Lgroovy/lang/Closure;Ljava/lang/Class;)")
                        && arguments.length > 0 && arguments[0].equals("asType")) {
                    addImplemented(lastType.getDescriptor());
                }
                references.mapMethodDesc(descriptor);
                for (Object argument : arguments) {
                    // A string is the name of the call, never a class name.
                    if (argument instanceof String call) {
                        references.addDynamicCall(call);
                    } else {
                        references.mapValue(argument);
                    }
                }
                mv.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
            } else {
                super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
            }
        }

        private void addImplemented(String descriptor) {
            if (descriptor.startsWith("L")) {
                references.implemented.add(descriptor.substring(1, descriptor.length() - 1));
            }
        }
    }
}
