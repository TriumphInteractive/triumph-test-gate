package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.Arrays;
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

    private final ProjectClasses project;
    private final HitStore store;
    private final Consumer<String> uncertain;

    ProjectClassTransformer(ProjectClasses project, HitStore store, Consumer<String> uncertain) {
        this.project = project;
        this.store = store;
        this.uncertain = uncertain;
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
            byte[] original = page ? classFile : original(files, loader, className, domain, classFile);
            if (original == null) {
                uncertain.accept("Class " + className + " was not loaded from the class files of the project");
                return null;
            }
            Set<String> methods = new TreeSet<>(EntryInstrumenter.methods(classFile));
            if (!page) {
                methods.removeAll(EntryInstrumenter.addedByJacoco(classFile, original));
                if (!methods.equals(new TreeSet<>(EntryInstrumenter.methods(original)))) {
                    uncertain.accept("Class " + className + " was loaded with other methods than its class file has");
                }
            }
            Map<String, Integer> ids = store.register(className, sha256(original), methods, page);
            return ids.isEmpty() ? null : EntryInstrumenter.instrument(classFile, ids);
        } catch (Throwable e) {
            uncertain.accept("Class " + className + " could not be instrumented: " + e);
            return null;
        }
    }

    /** The class file as the compiler wrote it; another agent may already have changed the bytes given to us. */
    private static byte[] original(List<Path> files, ClassLoader loader, String className, ProtectionDomain domain,
            byte[] given) throws IOException {
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(file);
            if (Arrays.equals(bytes, given)) {
                return bytes;
            }
        }
        Path location = location(domain);
        if (location != null) {
            Path loaded = location.resolve(className + ".class");
            for (Path file : files) {
                if (file.equals(loaded)) {
                    return Files.readAllBytes(file);
                }
            }
        }
        // For example from the jar of the project.
        try (InputStream resource = loader.getResourceAsStream(className + ".class")) {
            if (resource != null) {
                byte[] bytes = resource.readAllBytes();
                for (Path file : files) {
                    if (Arrays.equals(bytes, Files.readAllBytes(file))) {
                        return bytes;
                    }
                }
            }
        }
        return null;
    }

    private static Path location(ProtectionDomain domain) {
        CodeSource source = domain == null ? null : domain.getCodeSource();
        if (source == null || source.getLocation() == null || !"file".equals(source.getLocation().getProtocol())) {
            return null;
        }
        try {
            return Path.of(source.getLocation().toURI()).toRealPath();
        } catch (Exception e) {
            return null;
        }
    }

    /** Not cached by loader: a loader can define its own equality. */
    private static boolean seesRecorder(ClassLoader loader) {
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
