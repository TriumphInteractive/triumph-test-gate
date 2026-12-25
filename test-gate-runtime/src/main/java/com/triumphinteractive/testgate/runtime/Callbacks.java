package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Finds the callbacks of a project class: the methods that override a method of a library and return a value. A library
 * calls such a method where the static graph has no caller of the project, and may keep what it returns, so that later
 * tests never enter it. {@link Operation} lists the places where known frameworks do that; this is the net for the
 * others. Each call of a callback is a keep window of {@link BootRecorder#CALLBACKS}.
 *
 * <p>Not a callback: a method that only a type of the JDK declares, because the JDK keeps a result in an object that the
 * caller holds; a method without a result; a lambda, a method reference, and a closure, which have no type of their own
 * here; what the Groovy compiler writes into a class for a trait; and the contracts of {@link #EACH_TIME}.
 */
final class Callbacks {

    /**
     * Contracts whose library calls the method each time it needs the result and keeps nothing of it beyond the call,
     * as {@code Type#method}, with {@code *} for all types or all methods. An entry is a claim about the library: without
     * it, an edit of such a method is a full run in a project with a shared context, which is safe.
     */
    static final List<String> EACH_TIME = List.of(
            // The Groovy runtime asks for every call and every property. The compiler writes these methods itself.
            "groovy/lang/GroovyObject#*",
            "*#$getStaticMetaClass",
            // A script and a page run each time. What Grails keeps of a page is its class.
            "groovy/lang/Script#run",
            "org/grails/gsp/GroovyPage#*",
            // Operation.OBJECT observes this call, and Spring says there whether it keeps the object.
            "org/springframework/beans/factory/FactoryBean#getObject",
            // Operation.CONVERTER and Operation.ARGUMENT_RESOLVER observe the choice. The use runs each time.
            "org/springframework/core/convert/converter/Converter#convert",
            "org/springframework/core/convert/converter/GenericConverter#convert",
            "org/springframework/web/method/support/HandlerMethodArgumentResolver#resolveArgument",
            // Operation.DESERIALIZER observes the construction. The use runs each time.
            "tools/jackson/databind/ValueDeserializer#deserialize",
            // Operation.CONSTRAINT_VALIDATOR observes the creation. The question runs each time.
            "jakarta/validation/ConstraintValidator#isValid",
            // Operation.ADVICE observes the choice. The advice runs for each call, around all that the method does.
            "org/aopalliance/intercept/MethodInterceptor#invoke",
            // Asked for every request.
            "org/springframework/web/servlet/HandlerInterceptor#preHandle",
            "grails/artefact/Interceptor#before",
            "grails/artefact/Interceptor#after");

    private static final String OBJECT = "java/lang/Object";
    private static final String TRAIT_BRIDGE = "Lorg/codehaus/groovy/transform/trait/Traits$TraitBridge;";
    /** The accessors of the fields of a Groovy trait. The compiler writes them into each class that has the trait. */
    private static final String TRAIT_FIELDS = "$Trait$FieldHelper";

    /** @param methods name and descriptor of the methods that a subtype can override, or of those that may be callbacks */
    private record Shape(String superName, List<String> interfaces, Set<String> methods) {
    }

    private final ProjectClasses project;
    private final Map<ClassLoader, Map<String, Optional<Shape>>> shapes = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<String, Boolean> jdk = new ConcurrentHashMap<>();

    Callbacks(ProjectClasses project) {
        this.project = project;
    }

    /**
     * Name and descriptor of the callbacks of a class. The class files of its supertypes are read as resources of its
     * loader; no class is loaded. A supertype that cannot be read may declare anything, so every method that could be
     * a callback is one then.
     */
    Set<String> of(byte[] classFile, ClassLoader loader) {
        Shape own = shape(classFile, null);
        if (own.methods.isEmpty()) {
            return Set.of();
        }
        Set<String> inherited = new HashSet<>();
        Walk walk = new Walk(loader, inherited);
        walk.visit(own.superName, false);
        own.interfaces.forEach(name -> walk.visit(name, false));
        if (walk.unreadable) {
            return own.methods;
        }
        Set<String> result = new TreeSet<>(own.methods);
        result.retainAll(inherited);
        return result;
    }

    private final class Walk {

        private final ClassLoader loader;
        private final Set<String> inherited;
        private final Set<String> visited = new HashSet<>();
        private boolean unreadable;

        private Walk(ClassLoader loader, Set<String> inherited) {
            this.loader = loader;
            this.inherited = inherited;
        }

        /** @param throughLibrary a library type has this supertype, so the library can call through it */
        private void visit(String name, boolean throughLibrary) {
            if (name == null || name.equals(OBJECT) || !visited.add(name + throughLibrary)) {
                return;
            }
            boolean ofJdk = jdk.computeIfAbsent(name, Callbacks::isOfJdk);
            if (ofJdk && !throughLibrary) {
                return;
            }
            boolean ofProject = !ofJdk && !project.files(name).isEmpty();
            Shape shape = read(name, ofJdk, ofProject).orElse(null);
            if (shape == null) {
                unreadable = true;
                return;
            }
            boolean library = !ofProject;
            if (library && !name.endsWith(TRAIT_FIELDS)) {
                inherited.addAll(shape.methods);
            }
            visit(shape.superName, library);
            shape.interfaces.forEach(type -> visit(type, library));
        }

        private Optional<Shape> read(String name, boolean ofJdk, boolean ofProject) {
            return shapes.computeIfAbsent(loader, key -> new ConcurrentHashMap<>()).computeIfAbsent(name, key -> {
                try {
                    byte[] bytes = ofProject ? Files.readAllBytes(project.files(name).getFirst())
                            : resource(ofJdk ? ClassLoader.getPlatformClassLoader() : loader, name);
                    return Optional.ofNullable(bytes == null ? null : shape(bytes, name));
                } catch (IOException | RuntimeException e) {
                    return Optional.empty();
                }
            });
        }
    }

    private static boolean isOfJdk(String name) {
        return ClassLoader.getPlatformClassLoader().getResource(name + ".class") != null;
    }

    private static byte[] resource(ClassLoader loader, String name) throws IOException {
        try (InputStream in = loader.getResourceAsStream(name + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }

    /**
     * @param supertype the name of the class if it is read as a supertype: then the methods that a subtype can override
     *                  count, without the contracts of {@link #EACH_TIME}. Otherwise the methods of the class itself
     *                  that can be callbacks.
     */
    private static Shape shape(byte[] classFile, String supertype) {
        ClassReader reader = new ClassReader(classFile);
        Set<String> methods = new TreeSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                int never = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE
                        | (supertype == null ? Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE : Opcodes.ACC_FINAL);
                if ((access & never) != 0 || name.startsWith("<") || descriptor.endsWith(")V")
                        || (supertype != null && isEachTime(supertype, name))) {
                    return null;
                }
                String method = name + descriptor;
                methods.add(method);
                return supertype != null ? null : new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        if (annotation.equals(TRAIT_BRIDGE)) {
                            // Groovy wrote it for a trait: the code is in the trait, and the project calls it as its own.
                            methods.remove(method);
                        }
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new Shape(reader.getSuperName(), List.of(reader.getInterfaces()), methods);
    }

    static boolean isEachTime(String type, String method) {
        return EACH_TIME.contains(type + "#" + method) || EACH_TIME.contains(type + "#*")
                || EACH_TIME.contains("*#" + method);
    }
}
