package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Instruments the classes of the project. Registered as capable of retransformation, for two reasons: the JVM then runs
 * it after agents that are not (JaCoCo identifies a class by the bytes it is given, so it must see the original), and
 * calls it again when a mocking library retransforms a class. The result must be the same each time.
 */
final class ProjectClassTransformer implements ClassFileTransformer {

    /** Defines what Groovy compiles from a text at run time, and nothing else. */
    private static final String COMPILED_FROM_TEXT = "groovy.lang.GroovyClassLoader$InnerLoader";

    private final ProjectClasses project;
    private final Callbacks callbacks;
    private final HitStore store;
    private final Consumer<String> uncertain;
    private final Consumer<String> uncertainIfKept;

    ProjectClassTransformer(ProjectClasses project, HitStore store, Consumer<String> uncertain,
            Consumer<String> uncertainIfKept) {
        this.project = project;
        this.callbacks = new Callbacks(project, Callbacks.entries(System.getProperty(Callbacks.SETTING), uncertain),
                uncertain);
        this.store = store;
        this.uncertain = uncertain;
        this.uncertainIfKept = uncertainIfKept;
    }

    @Override
    public byte[] transform(ClassLoader loader, String givenName, Class<?> redefined, ProtectionDomain domain,
            byte[] classFile) {
        if (loader == null) {
            return null;
        }
        String className = givenName;
        try {
            if (className == null) {
                // The caller of defineClass may leave the name out.
                className = EntryInstrumenter.className(classFile);
            }
            boolean page = project.isRuntimePage(className, domain);
            List<Path> files = project.files(className);
            if (!page && files.isEmpty()) {
                return null;
            }
            if (!seesRecorder(loader)) {
                uncertain.accept("Class " + className + " was loaded by a class loader that cannot see the recorder");
                return null;
            }
            byte[] original = page ? classFile : original(files, classFile);
            Collection<String> methods;
            if (original != null) {
                methods = EntryInstrumenter.methods(original);
            } else {
                // A test that compiles an old or another version of a class has its own copy of it. The hits count
                // under the name, so the test still depends on the class. The boot set has methods, which the class
                // file may not have.
                (loader.getClass().getName().equals(COMPILED_FROM_TEXT) ? uncertainIfKept : uncertain)
                        .accept("Class " + className + " was loaded with other code than its class file has");
                original = Files.readAllBytes(files.getFirst());
                methods = EntryInstrumenter.methods(classFile);
            }
            Map<String, Integer> ids = store.register(className, sha256(original), new TreeSet<>(methods), page);
            // A page is no callback: it runs each time, and a page in the boot set would make every edit of it a full run.
            return ids.isEmpty() ? null
                    : EntryInstrumenter.instrument(classFile, ids, page ? Set.of() : callbacks.of(original, loader));
        } catch (Throwable e) {
            uncertain.accept("Class " + className + " could not be instrumented: " + Failures.text(e));
            return null;
        }
    }

    /**
     * The class file that has the code of the loaded class, or null. Only the loaded bytes count: where they come from,
     * or what the class loader returns as a resource, says nothing about them.
     */
    private static byte[] original(List<Path> files, byte[] loaded) throws IOException {
        List<byte[]> candidates = new ArrayList<>();
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(file);
            if (Arrays.equals(bytes, loaded)) {
                return bytes;
            }
            candidates.add(bytes);
        }
        for (byte[] bytes : candidates) {
            if (ClassComparison.sameApartFromProbes(bytes, loaded)) {
                return bytes;
            }
        }
        return null;
    }

    /** Not cached by loader: a loader can define its own equality. */
    static boolean seesRecorder(ClassLoader loader) {
        try {
            return loader == MethodEntry.class.getClassLoader()
                    || Class.forName(MethodEntry.class.getName(), false, loader) == MethodEntry.class;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
