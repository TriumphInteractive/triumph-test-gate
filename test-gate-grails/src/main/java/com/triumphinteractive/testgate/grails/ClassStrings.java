package com.triumphinteractive.testgate.grails;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** What the adapter reads from compiled classes: strings, injectable properties, tags, and static string fields. */
final class ClassStrings extends ClassVisitor {

    private static final String TAG = "Lgrails/gsp/Tag;";
    private static final String ARTEFACT = "Lgrails/artefact/Artefact;";

    /** String constants, and the names in Groovy call sites, which are strings as well. */
    final Set<String> strings = new TreeSet<>();
    /** Properties that Grails can inject by name. */
    final Set<String> properties = new TreeSet<>();
    final Set<String> tags = new TreeSet<>();
    /** Descriptors of the annotations of the class, with their string {@code value} or an empty string. */
    final Map<String, String> annotations = new HashMap<>();
    final Set<String> staticFields = new TreeSet<>();
    private final Map<String, String> staticStrings = new HashMap<>();

    private ClassStrings() {
        super(Opcodes.ASM9);
    }

    static ClassStrings of(byte[] bytes) {
        ClassStrings result = new ClassStrings();
        new ClassReader(bytes).accept(result, ClassReader.SKIP_FRAMES);
        return result;
    }

    /** Several classes read as one, for example an artefact with its closures, base classes, and traits. */
    static ClassStrings merge(List<ClassStrings> parts) {
        ClassStrings merged = new ClassStrings();
        for (ClassStrings part : parts) {
            merged.strings.addAll(part.strings);
            merged.properties.addAll(part.properties);
            merged.tags.addAll(part.tags);
            merged.staticFields.addAll(part.staticFields);
            part.staticStrings.forEach(merged.staticStrings::putIfAbsent);
        }
        return merged;
    }

    /** Kind of Grails artefact, for example {@code Controller}, or {@code null}. */
    String artefact() {
        return annotations.get(ARTEFACT);
    }

    /** The string that the class assigns to a static field, or {@code null} if it is something else. */
    String staticString(String field) {
        return staticStrings.get(field);
    }

    private void addConstant(Object value) {
        if (value instanceof String string) {
            strings.add(string);
        }
    }

    @Override
    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
        annotations.putIfAbsent(descriptor, "");
        return new Values() {
            @Override
            public void visit(String name, Object value) {
                super.visit(name, value);
                if ("value".equals(name) && value instanceof String string) {
                    annotations.put(descriptor, string);
                }
            }
        };
    }

    @Override
    public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
        addConstant(value);
        if ((access & Opcodes.ACC_STATIC) != 0) {
            staticFields.add(name);
            if (value instanceof String string) {
                staticStrings.put(name, string);
            }
        } else if ((access & Opcodes.ACC_SYNTHETIC) == 0 && !name.contains("__") && descriptor.startsWith("L")) {
            properties.add(name);
        }
        return new FieldVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                return new Values();
            }
        };
    }

    @Override
    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
        boolean instance = (access & Opcodes.ACC_PUBLIC) != 0
                && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC)) == 0;
        if (instance && name.length() > 3 && name.startsWith("set") && Type.getArgumentCount(descriptor) == 1) {
            properties.add(GrailsNames.propertyName(name.substring(3)));
        }
        if (instance && (descriptor.startsWith("(Ljava/util/Map;)") || descriptor.startsWith("(Lgroovy/lang/Closure;)")
                || descriptor.startsWith("(Ljava/util/Map;Lgroovy/lang/Closure;)"))) {
            tags.add(name);
        }
        return new Strings(name);
    }

    private class Values extends AnnotationVisitor {

        Values() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(String name, Object value) {
            addConstant(value);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String name, String descriptor) {
            return new Values();
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            return new Values();
        }
    }

    private final class Strings extends MethodVisitor {

        private final String method;
        private String last;

        Strings(String method) {
            super(Opcodes.ASM9);
            this.method = method;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (TAG.equals(descriptor)) {
                tags.add(method);
            }
            return new Values();
        }

        @Override
        public void visitLdcInsn(Object value) {
            addConstant(value);
            if (value instanceof String string) {
                last = string;
            }
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            for (Object argument : arguments) {
                addConstant(argument);
            }
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (opcode == Opcodes.PUTSTATIC) {
                if (method.equals("<clinit>") && last != null) {
                    staticStrings.putIfAbsent(name, last);
                }
                last = null;
            } else if (opcode == Opcodes.PUTFIELD && method.equals("<init>") && properties.contains(name)
                    && (descriptor.equals("Ljava/lang/Object;") || descriptor.equals("Lgroovy/lang/Closure;"))) {
                // A tag closure has an initial value, an injected property has none.
                tags.add(name);
            }
        }
    }
}
