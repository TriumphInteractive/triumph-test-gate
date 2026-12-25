package com.triumphinteractive.testgate.core.selection;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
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
 * <p>Each test task runs with a class path of its own, and a class loader takes a type from the first entry that
 * has it. So the type is looked up in each class path in its order, and only the types that are asked for are read.
 * An entry that cannot be opened counts as not there, as for a class loader.
 *
 * <p>A class loader also follows the references in the manifest of an archive, before it goes on to the next entry.
 * The build names what they lead to in the class path, in that order. A reference to a file that the class path of
 * the task does not have is a part of it that is not known here, so a type that was not found before is unknown.
 */
public final class LibraryAnnotations implements AutoCloseable {

    private static final Pattern VERSIONED = Pattern.compile("META-INF/versions/[0-9]+/(.+)");

    private final SortedMap<String, List<Path>> classPaths;
    private final Map<Path, Archive> archives = new HashMap<>();
    /** The files that a class path has, without links. Filled for a class path with an archive that has references. */
    private final Map<List<Path>, Set<Path>> files = new IdentityHashMap<>();
    private final Map<String, Optional<Set<SortedSet<String>>>> known = new HashMap<>();

    /**
     * @param versioned  names that the archive also has for single Java versions; empty unless it is a multi-release
     *                   archive
     * @param references the files that the manifest refers to as more of the class path, without links;
     *                   {@code null} if it has a reference that cannot be followed here
     */
    private record Archive(JarFile file, Set<String> versioned, List<Path> references) {
    }

    /** @param classPaths test task to its class directories and archives, in the order in which classes are looked up */
    public LibraryAnnotations(SortedMap<String, List<Path>> classPaths) {
        this.classPaths = new TreeMap<>(classPaths);
    }

    /** One class path for all tests. */
    public LibraryAnnotations(List<Path> classPath) {
        this(new TreeMap<>(Map.of("", List.copyOf(classPath))));
    }

    /** Knows no type, as for a build that does not say what the tests run with. */
    public static LibraryAnnotations none() {
        return new LibraryAnnotations(new TreeMap<>());
    }

    /**
     * @param type internal name
     * @return what the type is composed of in each class path that has it: the internal names of the annotations on
     *         it. Empty if no class path has the type, or if one has it in a way that does not say which class the
     *         tests load: a class file that cannot be read, or another version of it in a multi-release archive
     */
    public Optional<Set<SortedSet<String>>> of(String type) {
        return known.computeIfAbsent(type, this::read);
    }

    private Optional<Set<SortedSet<String>>> read(String type) {
        Set<SortedSet<String>> compositions = new LinkedHashSet<>();
        for (List<Path> classPath : classPaths.values()) {
            try {
                first(classPath, type + ".class").ifPresent(content -> compositions.add(annotations(content)));
            } catch (IOException | RuntimeException e) {
                return Optional.empty();
            }
        }
        return compositions.isEmpty() ? Optional.empty() : Optional.of(compositions);
    }

    /**
     * @return the content of the first file with this name, or empty if no entry has one
     * @throws IOException if the file cannot be read, or if it is not certain which one the tests load
     */
    private Optional<byte[]> first(List<Path> classPath, String name) throws IOException {
        for (Path entry : classPath) {
            if (Files.isDirectory(entry)) {
                Path file = entry.resolve(name);
                if (Files.isRegularFile(file)) {
                    return Optional.of(Files.readAllBytes(file));
                }
                continue;
            }
            Archive archive = archive(entry);
            if (archive == null) {
                continue;
            }
            if (archive.versioned().contains(name)) {
                throw new IOException(entry + " has " + name + " for single Java versions");
            }
            ZipEntry found = archive.file().getEntry(name);
            if (found != null) {
                try (InputStream in = archive.file().getInputStream(found)) {
                    return Optional.of(in.readAllBytes());
                }
            }
            if (archive.references() == null || !filesOf(classPath).containsAll(archive.references())) {
                throw new IOException("The manifest of " + entry + " refers to a file that the class path lacks");
            }
        }
        return Optional.empty();
    }

    private Set<Path> filesOf(List<Path> classPath) {
        return files.computeIfAbsent(classPath, entries -> {
            Set<Path> real = new HashSet<>();
            for (Path entry : entries) {
                try {
                    real.add(entry.toRealPath());
                } catch (IOException e) {
                    // Not there, so no reference leads to it.
                }
            }
            return real;
        });
    }

    /** @return {@code null} for a file that is not there or is no archive */
    private Archive archive(Path entry) {
        if (!archives.containsKey(entry)) {
            Archive opened = null;
            JarFile file = null;
            try {
                if (Files.isRegularFile(entry)) {
                    // Without the handling of versions of the runtime: all entries are looked at as they are.
                    file = new JarFile(entry.toFile());
                    Manifest manifest = file.getManifest();
                    opened = new Archive(file, versioned(file, manifest), references(entry, manifest));
                }
            } catch (IOException | RuntimeException e) {
                close(file);
            }
            archives.put(entry, opened);
        }
        return archives.get(entry);
    }

    /**
     * What the attribute {@code Class-Path} of a manifest leads to. A class loader skips a file that is not there.
     *
     * @return {@code null} if a reference is no file, or cannot be read as one
     */
    private static List<Path> references(Path entry, Manifest manifest) {
        String value = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
        List<Path> files = new ArrayList<>();
        for (String reference : value == null ? new String[0] : value.trim().split(" +")) {
            try {
                Path file = Path.of(entry.toUri().resolve(reference));
                if (Files.exists(file)) {
                    files.add(file.toRealPath());
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return files;
    }

    private static Set<String> versioned(JarFile file, Manifest manifest) {
        Set<String> names = new TreeSet<>();
        if (manifest != null
                && "true".equalsIgnoreCase(manifest.getMainAttributes().getValue(Attributes.Name.MULTI_RELEASE))) {
            file.stream().forEach(entry -> {
                Matcher versioned = VERSIONED.matcher(entry.getName());
                if (versioned.matches()) {
                    names.add(versioned.group(1));
                }
            });
        }
        return names;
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
        List<Archive> open = new ArrayList<>(archives.values());
        archives.clear();
        for (Archive archive : open) {
            if (archive != null) {
                close(archive.file());
            }
        }
    }

    private static void close(JarFile file) {
        try {
            if (file != null) {
                file.close();
            }
        } catch (IOException e) {
            // Nothing was written.
        }
    }
}
