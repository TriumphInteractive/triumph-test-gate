package com.triumphinteractive.testgate.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SHA-256 digests of the files on test class paths. A run looks at each class path when it is planned, directly before
 * its tests, and directly after them, and the tasks of a project share most of their libraries, so one instance lives
 * as long as the build and reads a file again only if it may have changed.
 *
 * <p>A file counts as unchanged while its size, its modification time, and its file key (where the file system has
 * one) are the same, and only if it was already older than the coarsest clock of a file system when it was read: a
 * file that was written a moment before could be written again with the same time. That is the rule of Git for its
 * index. Not noticed: a file that is changed in place to the same size and then gets its old modification time back.
 */
public final class Digests {

    /** FAT counts in steps of two seconds. */
    static final long COARSEST_CLOCK_MILLIS = 3000;

    /** The entries of an archive as the JVM finds them: one content for each name. */
    public record Archive(SortedMap<String, String> entries, SortedSet<String> duplicates) {
    }

    private record Known<T>(long size, FileTime modified, Object key, long read, T value) {

        boolean stillHolds(BasicFileAttributes now) {
            return size == now.size() && modified.equals(now.lastModifiedTime()) && Objects.equals(key, now.fileKey())
                    && modified.toMillis() + COARSEST_CLOCK_MILLIS < read;
        }
    }

    private final Map<Path, Known<String>> files = new ConcurrentHashMap<>();
    private final Map<Path, Known<Archive>> archives = new ConcurrentHashMap<>();
    private final Map<Path, Known<List<File>>> classPaths = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private final AtomicLong read = new AtomicLong();
    private final AtomicLong reused = new AtomicLong();

    public Digests() {
        this(System::currentTimeMillis);
    }

    Digests(LongSupplier clock) {
        this.clock = clock;
    }

    /** Of a file, or of the names and the digests of all files below a directory. */
    public String of(File file) {
        if (!file.isDirectory()) {
            return ofFile(file.toPath());
        }
        MessageDigest digest = sha256();
        TestSetup.files(file.toPath()).forEach((name, child) ->
                digest.update((name + "\n" + ofFile(child) + "\n").getBytes(StandardCharsets.UTF_8)));
        return HexFormat.of().formatHex(digest.digest());
    }

    public String ofFile(Path file) {
        return known(files, file, Digests::read);
    }

    /** Each entry of a zip file that is not a directory, by its name. */
    public Archive ofArchive(File archive) {
        return known(archives, archive.toPath(), Digests::readArchive);
    }

    /**
     * The files that the manifest of a jar adds to a class path with {@code Class-Path}, as the JVM resolves them:
     * relative to the directory of the jar. Whether they exist is not asked here. Empty for a file that is no archive.
     */
    public List<File> classPath(File archive) {
        return known(classPaths, archive.toPath(), Digests::readClassPath, false);
    }

    /** How often this build has read a file, and how often it knew the digest already. For the log. */
    public String counts() {
        return read.get() + " files read, " + reused.get() + " digests reused";
    }

    private <T> T known(Map<Path, Known<T>> all, Path file, Function<Path, T> reader) {
        return known(all, file, reader, true);
    }

    /** @param counted whether the content is read, and not only the table of contents and one entry */
    private <T> T known(Map<Path, Known<T>> all, Path file, Function<Path, T> reader, boolean counted) {
        try {
            BasicFileAttributes now = Files.readAttributes(file, BasicFileAttributes.class);
            Known<T> before = all.get(file);
            if (before != null && before.stillHolds(now)) {
                if (counted) {
                    reused.incrementAndGet();
                }
                return before.value;
            }
            if (counted) {
                this.read.incrementAndGet();
            }
            // Before the content: a change while it is read then looks younger than this.
            long read = clock.getAsLong();
            T value = reader.apply(file);
            all.put(file, new Known<>(now.size(), now.lastModifiedTime(), now.fileKey(), read, value));
            return value;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    private static String read(Path file) {
        MessageDigest digest = sha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * By the table of contents, as class loaders read an archive. Two entries can have one name; the JVM then finds one
     * of them, and that one is read here.
     */
    private static Archive readArchive(Path file) {
        SortedMap<String, String> entries = new TreeMap<>();
        SortedSet<String> duplicates = new TreeSet<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                if (entries.containsKey(entry.getName())) {
                    duplicates.add(entry.getName());
                    continue;
                }
                MessageDigest digest = sha256();
                try (InputStream in = new DigestInputStream(zip.getInputStream(zip.getEntry(entry.getName())), digest)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                entries.put(entry.getName(), HexFormat.of().formatHex(digest.digest()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        return new Archive(Collections.unmodifiableSortedMap(entries), Collections.unmodifiableSortedSet(duplicates));
    }

    /**
     * As the class loader of the JVM does it: the references are separated by spaces, each is a URL relative to the
     * jar, and only files count.
     */
    private static List<File> readClassPath(Path file) {
        String value;
        try (JarFile jar = new JarFile(file.toFile(), false)) {
            Manifest manifest = jar.getManifest();
            value = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
        } catch (IOException e) {
            // Not an archive. The JVM finds nothing in it either.
            return List.of();
        }
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<File> result = new ArrayList<>();
        for (String reference : value.strip().split("\\s+")) {
            try {
                URI resolved = file.toUri().resolve(new URI(reference));
                if ("file".equals(resolved.getScheme())) {
                    result.add(new File(resolved).toPath().normalize().toFile());
                }
            } catch (URISyntaxException | IllegalArgumentException e) {
                // The JVM cannot follow such a reference either.
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** The SHA-256 of a text, in hexadecimal digits. */
    static String ofText(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
