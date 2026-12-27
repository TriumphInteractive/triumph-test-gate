package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The class files of the project, by internal class name. */
final class ProjectClasses {

    private static final String EXTENSION = ".class";

    private final Map<String, List<Path>> files = new HashMap<>();
    /** Whether a page class from this location is one of a library. */
    private final Map<String, Boolean> libraries = new ConcurrentHashMap<>();

    /** Null without a list that other JVMs read too. */
    private final SharedSupertypes shared;

    /** @param directories class directories; one that does not exist has no classes */
    ProjectClasses(List<Path> directories) throws IOException {
        this(directories, null);
    }

    /**
     * The state of the class files is the name, the size, and the time of each one, and the time of the list, which the
     * build writes anew for each recording: what another recording left is never used.
     */
    private ProjectClasses(List<Path> directories, Path list) throws IOException {
        List<String> state = new ArrayList<>();
        for (Path directory : directories) {
            if (Files.isDirectory(directory)) {
                add(directory.toRealPath(), state);
            }
        }
        if (list == null) {
            shared = null;
            return;
        }
        Collections.sort(state);
        MessageDigest digest = SharedSupertypes.sha256();
        digest.update(Files.getLastModifiedTime(list).toString().getBytes(StandardCharsets.UTF_8));
        state.forEach(file -> digest.update(('\n' + file).getBytes(StandardCharsets.UTF_8)));
        shared = new SharedSupertypes(list.resolveSibling(list.getFileName() + ".supertypes"),
                HexFormat.of().formatHex(digest.digest()));
    }

    /**
     * The supertypes of each class, from the class files or from another JVM that has read them.
     *
     * @param read     reads the class files
     * @param complete whether that found everything
     */
    Map<String, Set<String>> supertypes(Supplier<Map<String, Set<String>>> read, BooleanSupplier complete) {
        return shared == null ? read.get() : shared.get(read, complete);
    }

    /** Reads the file named by {@code testgate.classes}. */
    static ProjectClasses read(Path list) throws IOException {
        List<Path> directories = new ArrayList<>();
        for (String line : Files.readAllLines(list)) {
            if (!line.isBlank()) {
                directories.add(Path.of(line.strip()));
            }
        }
        return new ProjectClasses(directories, list);
    }

    Set<String> names() {
        return files.keySet();
    }

    /** Normally one file; several if test source sets of different tasks contain the same class name. */
    List<Path> files(String className) {
        return files.getOrDefault(className, List.of());
    }

    /**
     * A Groovy server page that was compiled by the running application. Grails makes its name from the absolute path of
     * the file, or counts with the prefix {@code gsp_script_} if there is none.
     *
     * <p>{@code gsp_} is also the prefix of the pages that a build compiles. Those of the project are in {@link #files},
     * and one from the archive of a library, which Grails loads with its plugin, never changes with the project. One
     * from anywhere else counts, so that the merge hears of a page of the project that no class directory has.
     *
     * @param domain protection domain of the class, or {@code null}
     */
    boolean isRuntimePage(String className, ProtectionDomain domain) {
        int nested = className.indexOf('$');
        String page = nested < 0 ? className : className.substring(0, nested);
        if (files.containsKey(className) || page.indexOf('/') >= 0) {
            return false;
        }
        boolean prefix = page.startsWith("gsp_");
        return isScript(domain) ? prefix || page.endsWith("_gsp") : prefix && !isOfLibrary(domain);
    }

    private boolean isOfLibrary(ProtectionDomain domain) {
        URL location = location(domain);
        return location != null && libraries.computeIfAbsent(location.toString(), this::isLibrary);
    }

    /**
     * An archive that can be read and has classes in packages that the project does not have, for one can be the jar of a
     * project. An application may replace classes of a plugin by its own ones with the same names. Their code differs,
     * so one class with the very code of the project says that the archive is made from the project. Classes without a
     * package do not count: a plugin and an application can both have their own {@code UrlMappings}. An application that
     * was packaged as a whole has its classes in a directory of the archive.
     */
    private boolean isLibrary(String location) {
        try {
            Path archive = Path.of(URI.create(location));
            if (!Files.isRegularFile(archive)) {
                return false;
            }
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                boolean others = false;
                for (ZipEntry entry : Collections.list(zip.entries())) {
                    String name = entry.getName();
                    if (!name.endsWith(EXTENSION) || name.indexOf('/') < 0 || name.startsWith("META-INF/")) {
                        continue;
                    }
                    if (name.startsWith("BOOT-INF/classes/") || name.startsWith("WEB-INF/classes/")) {
                        return false;
                    }
                    List<Path> own = files(name.substring(0, name.length() - EXTENSION.length()));
                    others |= own.isEmpty();
                    for (Path file : own) {
                        if (Files.size(file) == entry.getSize()
                                && Arrays.equals(Files.readAllBytes(file), zip.getInputStream(entry).readAllBytes())) {
                            return false;
                        }
                    }
                }
                return others;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Defined by a {@code GroovyClassLoader} from text. */
    private static boolean isScript(ProtectionDomain domain) {
        URL location = location(domain);
        return location != null && location.getProtocol().equals("file") && location.getPath().equals("/groovy/script");
    }

    private static URL location(ProtectionDomain domain) {
        CodeSource source = domain == null ? null : domain.getCodeSource();
        return source == null ? null : source.getLocation();
    }

    private void add(Path directory, List<String> state) throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String name = directory.relativize(file).toString().replace('\\', '/');
                if (name.endsWith(EXTENSION)) {
                    files.computeIfAbsent(name.substring(0, name.length() - EXTENSION.length()),
                            key -> new ArrayList<>(1)).add(file);
                    state.add(file + "\n" + attributes.size() + "\n" + attributes.lastModifiedTime());
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
