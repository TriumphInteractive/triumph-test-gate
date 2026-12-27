package com.triumphinteractive.testgate.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The supertypes of all classes of the project, in a file beside the list of the class directories. The test JVMs of a
 * task start with the same classes, so the first one reads the class files, and the others, which wait for it, read
 * only this file.
 *
 * <p>The file is only a shortcut. It names the state of the class files that it was made from, see
 * {@link ProjectClasses}, and ends with a digest of its content. With another state, with damage, or if the file system
 * does not let it be read, locked, or written, a JVM reads the class files itself.
 */
final class SharedSupertypes {

    private static final String FORMAT = "testgate-supertypes-1";
    private static final int DIGEST = 32;

    private final Path file;
    /** The state of the class files. */
    private final String state;

    SharedSupertypes(Path file, String state) {
        this.file = file;
        this.state = state;
    }

    /**
     * @param read     reads the class files
     * @param complete whether that found everything. If not, each JVM has to find the problem for its own recording
     */
    Map<String, Set<String>> get(Supplier<Map<String, Set<String>>> read, BooleanSupplier complete) {
        Map<String, Set<String>> known = load();
        if (known != null) {
            return known;
        }
        try (FileChannel channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            // Until the channel is closed.
            channel.lock();
            known = load();
            if (known == null) {
                known = read.get();
                if (complete.getAsBoolean()) {
                    store(known);
                }
            }
        } catch (IOException | OverlappingFileLockException e) {
            // Whoever could not share has read the class files, or does it now.
        }
        return known != null ? known : read.get();
    }

    private Map<String, Set<String>> load() {
        try {
            byte[] bytes = Files.readAllBytes(file);
            int end = bytes.length - DIGEST;
            if (end < 0 || !Arrays.equals(digest(bytes, end), 0, DIGEST, bytes, end, bytes.length)) {
                return null;
            }
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes, 0, end));
            if (!in.readUTF().equals(FORMAT) || !in.readUTF().equals(state)) {
                return null;
            }
            Map<String, Set<String>> result = new HashMap<>();
            for (int classes = in.readInt(); classes > 0; classes--) {
                String name = in.readUTF();
                Set<String> types = new TreeSet<>();
                for (int count = in.readInt(); count > 0; count--) {
                    types.add(in.readUTF());
                }
                result.put(name, types);
            }
            return result;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void store(Map<String, Set<String>> supertypes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeUTF(FORMAT);
        out.writeUTF(state);
        out.writeInt(supertypes.size());
        for (Map.Entry<String, Set<String>> type : new TreeMap<>(supertypes).entrySet()) {
            out.writeUTF(type.getKey());
            out.writeInt(type.getValue().size());
            for (String supertype : type.getValue()) {
                out.writeUTF(supertype);
            }
        }
        out.write(digest(bytes.toByteArray(), bytes.size()));
        // A reader sees the old or the new content, never a part. Only the holder of the lock writes.
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(temporary, bytes.toByteArray());
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            // It is still there if another JVM reads the file at this moment, on Windows.
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] digest(byte[] bytes, int end) {
        MessageDigest digest = sha256();
        digest.update(bytes, 0, end);
        return digest.digest();
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
