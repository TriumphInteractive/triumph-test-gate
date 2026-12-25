package com.triumphinteractive.testgate.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Only a file with one kind of line ending can be the same file with the other one. */
class FileContentTest {

    private static final UnaryOperator<String> STORED = digest -> "stored " + digest;

    @TempDir
    Path temp;

    private FileContent of(String text) throws IOException {
        return FileContent.of(Files.write(temp.resolve("file"), text.getBytes(StandardCharsets.ISO_8859_1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "one\ntwo\n", "one\n\ntwo", "\n", "a\0b\n"})
    void fileWithLineFeedsOnlyHasTheEndingLf(String text) throws IOException {
        assertEquals(new FileContent(Digests.sha256(text), LineEnding.LF, Digests.sha256(text)), of(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"one\r\ntwo\r\n", "one\r\n\r\ntwo", "\r\n"})
    void fileWithCarriageReturnBeforeEachLineFeedHasTheEndingCrlf(String text) throws IOException {
        assertEquals(new FileContent(Digests.sha256(text), LineEnding.CRLF, Digests.sha256(text.replace("\r", ""))),
                of(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"one\r\ntwo\n", "one\ntwo\r\n", "one\rtwo", "one\r", "one\r\r\ntwo\r\n", "\r",
        "one\r\ntwo\r"})
    void fileWithMixedEndingsOrALoneCarriageReturnHasNoEnding(String text) throws IOException {
        assertEquals(new FileContent(Digests.sha256(text), null, null), of(text));
    }

    /** A file without a carriage return that fits into one read needs one digest, and a longer one needs both. */
    @Test
    void lengthOfAFileDoesNotChangeWhatIsKnownOfIt() throws IOException {
        for (int length : new int[] {65535, 65536, 65537, 200000}) {
            String unix = "x\n".repeat(length / 2) + "y".repeat(length % 2);
            assertEquals(new FileContent(Digests.sha256(unix), LineEnding.LF, Digests.sha256(unix)), of(unix),
                    length + " bytes");
            String late = unix + "end\r\n";
            assertEquals(new FileContent(Digests.sha256(late), null, null), of(late), length + " bytes");
            String windows = "x".repeat(length) + "\r\nend\r\n";
            assertEquals(new FileContent(Digests.sha256(windows), LineEnding.CRLF,
                    Digests.sha256(windows.replace("\r", ""))), of(windows), length + " bytes");
        }
    }

    /** The file is read in pieces, and a line ending can lie across two of them. */
    @Test
    void lineEndingAcrossTwoReadsIsOne() throws IOException {
        for (int before : new int[] {65535, 65536, 131071}) {
            String text = "x".repeat(before) + "\r\n" + "y".repeat(70000) + "\r\n";
            assertEquals(new FileContent(Digests.sha256(text), LineEnding.CRLF,
                    Digests.sha256(text.replace("\r", ""))), of(text), "after " + before + " bytes");
            String lone = "x".repeat(before) + "\rz\r\n";
            assertNull(of(lone).ending(), "after " + before + " bytes");
        }
    }

    @Test
    void baselineNamesTheTextAndItsEndingOnlyForAFileOfACheckout() throws IOException {
        FileContent unix = of("one\ntwo\n");
        FileContent windows = of("one\r\ntwo\r\n");
        String text = "stored " + Digests.sha256("one\ntwo\n");
        assertEquals(text + " lf", unix.recorded(true, STORED));
        assertEquals(text + " crlf", windows.recorded(true, STORED));
        assertEquals(unix.recorded(true, STORED), windows.recordedWithOtherEnding(STORED));
        assertEquals(windows.recorded(true, STORED), unix.recordedWithOtherEnding(STORED));
        // Not from a checkout: the bytes are all that is known.
        assertEquals(text, unix.recorded(false, STORED));
        assertEquals("stored " + Digests.sha256("one\r\ntwo\r\n"), windows.recorded(false, STORED));
        assertNotEquals(unix.recorded(false, STORED), windows.recorded(false, STORED));

        FileContent mixed = of("one\r\ntwo\n");
        assertEquals("stored " + mixed.sha256(), mixed.recorded(true, STORED));
        assertNull(mixed.recordedWithOtherEnding(STORED));
    }

    @Test
    void failureNamesTheFile() {
        Path missing = temp.resolve("missing");
        IOException failure = org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                () -> FileContent.of(missing));
        assertEquals(true, failure.getMessage().startsWith("Cannot read " + missing + " ("), failure.getMessage());
    }
}
