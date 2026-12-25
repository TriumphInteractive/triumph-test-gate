package com.triumphinteractive.testgate.gradle.internal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.gradle.api.GradleException;

/**
 * The files that the manifest of a jar adds to a class path ({@code Class-Path}), found as the class loader of the
 * JVM finds them: each reference is resolved as a URL against the URL of the jar, by the URL handler of the platform,
 * which on Windows takes a backslash for a slash. What is no file URL after that is nothing to the JVM. A reference
 * that ends with a slash names a directory, any other one an archive. A test compares this with a class loader of the
 * JVM that runs it.
 */
final class ManifestClassPath {

    private static final boolean WINDOWS = File.separatorChar == '\\';

    /** @param url what the JVM resolves the references in the manifest of this file against */
    record Target(File file, URL url) {
    }

    private ManifestClassPath() {
    }

    /** The URL of a file on the class path of a JVM, which starts from the real place of the file. */
    static URL url(File file) {
        try {
            return file.getCanonicalFile().toURI().toURL();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot resolve " + file, e);
        }
    }

    /**
     * @param jar        the jar, for a message
     * @param base       the URL of the jar
     * @param references the words of {@code Class-Path} in its manifest
     * @return the archives and directories among them that exist, in order
     * @throws GradleException for a reference that the versions of Java do not read in one way
     */
    @SuppressWarnings("deprecation") // The JVM resolves these references with this constructor, and nothing else does it alike.
    static List<Target> targets(File jar, URL base, List<String> references) {
        List<Target> result = new ArrayList<>();
        for (String reference : references) {
            URL url;
            try {
                url = new URL(base, reference);
            } catch (MalformedURLException e) {
                // A drive letter or an unknown scheme. The JVM gives up the whole manifest then, and the jar with it.
                return List.of();
            }
            if (!"file".equalsIgnoreCase(url.getProtocol())) {
                continue;
            }
            File file = file(jar, reference, url);
            if (file != null && (url.getFile().endsWith("/") ? file.isDirectory() : file.isFile())) {
                result.add(new Target(file, url));
            }
        }
        return result;
    }

    /** The file of a file URL as the JVM opens it, or null if it opens none. */
    private static File file(File jar, String reference, URL url) {
        String host = url.getHost();
        boolean local = host == null || host.isEmpty() || host.equalsIgnoreCase("localhost");
        if (!local && !WINDOWS) {
            return null;
        }
        String path;
        try {
            path = decoded(url.getFile());
        } catch (RuntimeException e) {
            throw new GradleException("The test gate cannot tell which file the manifest of " + jar + " adds to the "
                    + "class path with '" + reference + "' (Class-Path): a percent sign there starts no escape, and "
                    + "the versions of Java do not agree on what that means. Correct the manifest, or take the jar "
                    + "off the class path of the tests.");
        }
        if (WINDOWS) {
            path = (local ? "" : "\\\\" + host) + path.replace('/', '\\');
        }
        try {
            return new File(path).toPath().toAbsolutePath().normalize().toFile();
        } catch (InvalidPathException e) {
            // No file has such a name.
            return null;
        }
    }

    /** Escapes are bytes of UTF-8, as for the JVM. */
    private static String decoded(String path) {
        if (path.indexOf('%') < 0) {
            return path;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int at = 0; at < path.length();) {
            if (path.charAt(at) == '%') {
                bytes.write(HexFormat.fromHexDigits(path, at + 1, at + 3));
                at += 3;
            } else {
                int end = path.indexOf('%', at);
                end = end < 0 ? path.length() : end;
                bytes.writeBytes(path.substring(at, end).getBytes(StandardCharsets.UTF_8));
                at = end;
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
