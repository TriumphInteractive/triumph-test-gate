package com.triumphinteractive.testgate.core.selection;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Says what an annotation type of a library is composed of: the annotations that it carries itself. The graph has
 * this for the types of the project only. A library can hide a stereotype of a framework behind a name of its own,
 * and then the name alone says nothing.
 *
 * <p>The class files are read from the class path that the tests run with, and only for the types that are asked
 * for. A file that cannot be opened or read counts as not there.
 */
public final class LibraryAnnotations implements AutoCloseable {

    private final List<Path> classPath;
    /** {@code null} for a file that is no archive. */
    private final Map<Path, ZipFile> archives = new HashMap<>();
    private final Map<String, Optional<SortedSet<String>>> known = new HashMap<>();

    /** @param classPath class directories and archives, in the order in which classes are looked up */
    public LibraryAnnotations(List<Path> classPath) {
        this.classPath = List.copyOf(classPath);
    }

    /** Knows no type, as for a build that does not say what the tests run with. */
    public static LibraryAnnotations none() {
        return new LibraryAnnotations(List.of());
    }

    /**
     * @param type internal name
     * @return internal names of the annotations on the type; empty if the class path does not have the type
     */
    public Optional<SortedSet<String>> of(String type) {
        return known.computeIfAbsent(type, this::read);
    }

    private Optional<SortedSet<String>> read(String type) {
        for (Path entry : classPath) {
            try {
                byte[] content = content(entry, type + ".class");
                if (content != null) {
                    return Optional.of(annotations(content));
                }
            } catch (IOException | RuntimeException e) {
                // Not there for us. The next entry may have it, as for a class loader that skips a broken archive.
            }
        }
        return Optional.empty();
    }

    private byte[] content(Path entry, String name) throws IOException {
        if (Files.isDirectory(entry)) {
            Path file = entry.resolve(name);
            return Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        }
        if (!archives.containsKey(entry)) {
            ZipFile opened = null;
            try {
                opened = Files.isRegularFile(entry) ? new ZipFile(entry.toFile()) : null;
            } finally {
                archives.put(entry, opened);
            }
        }
        ZipFile archive = archives.get(entry);
        ZipEntry found = archive == null ? null : archive.getEntry(name);
        if (found == null) {
            return null;
        }
        try (InputStream in = archive.getInputStream(found)) {
            return in.readAllBytes();
        }
    }

    private static SortedSet<String> annotations(byte[] classFile) {
        SortedSet<String> annotations = new TreeSet<>();
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                annotations.add(Type.getType(descriptor).getInternalName());
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return annotations;
    }

    @Override
    public void close() {
        List<ZipFile> open = new ArrayList<>(archives.values());
        archives.clear();
        for (ZipFile archive : open) {
            try {
                if (archive != null) {
                    archive.close();
                }
            } catch (IOException e) {
                // Nothing was written.
            }
        }
    }
}
