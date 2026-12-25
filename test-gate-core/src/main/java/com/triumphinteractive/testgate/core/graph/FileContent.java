package com.triumphinteractive.testgate.core.graph;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.UnaryOperator;

/**
 * What the gate keeps of the bytes of a file. They are all bytes of the file, except for what {@link #of} names.
 *
 * <p>A checkout on another system can write the same text with the other line ending. That is the only difference
 * between two files that the gate can call none, so the content says whether the file has one kind of line ending
 * throughout: only line feeds, or only a carriage return before each line feed and nowhere else. Such a file is
 * known by its ending and by the digest of its bytes with line feeds, which together stand for exactly its bytes.
 *
 * @param sha256       of the bytes
 * @param ending       the one kind of line ending; {@link LineEnding#LF} for a file without any line ending.
 *                     {@code null} for mixed endings and for a carriage return that is not before a line feed
 * @param sha256WithLf of the bytes with every line ending as a line feed; {@code null} together with {@code ending}
 */
public record FileContent(String sha256, LineEnding ending, String sha256WithLf) {

    private static final int BUFFER = 1 << 16;
    /** Many small files are read by a few threads. */
    private static final ThreadLocal<byte[]> BUFFERS = ThreadLocal.withInitial(() -> new byte[BUFFER]);

    /** Something in a source directory that has no bytes, such as a device. */
    static FileContent notAFile() {
        return new FileContent("not a file", null, null);
    }

    /**
     * How a baseline names the content.
     *
     * @param checkedOut the file is what a checkout writes at this place, with this line ending. Only then can a
     *                   later checkout with the other ending be the same file
     * @param stored     converts a SHA-256 to the form in which the baseline keeps it
     */
    public String recorded(boolean checkedOut, UnaryOperator<String> stored) {
        return checkedOut && ending != null ? stored.apply(sha256WithLf) + " " + ending.label()
                : stored.apply(sha256);
    }

    /** As {@link #recorded} names the same text if it was checked out with the other line ending. */
    public String recordedWithOtherEnding(UnaryOperator<String> stored) {
        return ending == null ? null : stored.apply(sha256WithLf) + " " + ending.other().label();
    }

    /**
     * The content of a file: all of its bytes, with one exception. Of a file that {@link BuildInfo} knows, the time
     * of the build is left out, here and so wherever the gate compares files. Such a file is some lines long; a
     * larger one is not read into memory, and all of its bytes count.
     */
    public static FileContent of(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            if (!BuildInfo.is(file)) {
                return of(in);
            }
            byte[] start = in.readNBytes(BuildInfo.MAX_SIZE + 1);
            return of(start.length > BuildInfo.MAX_SIZE ? new SequenceInputStream(new ByteArrayInputStream(start), in)
                    : new ByteArrayInputStream(BuildInfo.withoutTime(start)));
        } catch (IOException e) {
            // The message of the operating system can lack the path, for example for a locked file.
            throw new IOException("Cannot read " + file + " (" + e + ").", e);
        }
    }

    private static FileContent of(InputStream in) throws IOException {
        MessageDigest bytes = newDigest();
        // Only for a file with a carriage return or with more bytes than one buffer. For every other file the bytes
        // with line feeds are its bytes, and most files are of that kind.
        MessageDigest withLf = null;
        boolean uniform = true;
        boolean afterCr = false;
        boolean crlf = false;
        boolean lf = false;
        byte[] buffer = BUFFERS.get();
        byte[] kept = null;
        // A read that is shorter than the buffer is the last one.
        for (int length = in.readNBytes(buffer, 0, BUFFER); length > 0; length = in.readNBytes(buffer, 0, BUFFER)) {
            bytes.update(buffer, 0, length);
            if (withLf == null) {
                if (length < BUFFER && !hasCarriageReturn(buffer, length)) {
                    break;
                }
                withLf = newDigest();
                kept = new byte[BUFFER];
            }
            int size = 0;
            for (int i = 0; i < length && uniform; i++) {
                byte value = buffer[i];
                if (afterCr && value != '\n') {
                    uniform = false;
                } else if (value == '\r') {
                    afterCr = true;
                } else {
                    crlf |= afterCr;
                    lf |= value == '\n' && !afterCr;
                    afterCr = false;
                    kept[size++] = value;
                }
            }
            withLf.update(kept, 0, size);
        }
        String sha256 = HexFormat.of().formatHex(bytes.digest());
        if (!uniform || afterCr || crlf && lf) {
            return new FileContent(sha256, null, null);
        }
        return new FileContent(sha256, crlf ? LineEnding.CRLF : LineEnding.LF,
                crlf ? HexFormat.of().formatHex(withLf.digest()) : sha256);
    }

    private static boolean hasCarriageReturn(byte[] buffer, int length) {
        for (int i = 0; i < length; i++) {
            if (buffer[i] == '\r') {
                return true;
            }
        }
        return false;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
