package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.graph.FileContent;
import com.triumphinteractive.testgate.core.graph.LineEnding;
import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** What the source directories add to the changes that Git reports. */
class WorkingTreeTest {

    private static final String FILE = "src/main/resources/a.txt";
    /** The baseline keeps a digest in a form of its own, here with a prefix. */
    private static final UnaryOperator<String> STORED = digest -> "stored " + digest;

    private final SortedMap<String, String> recorded = new TreeMap<>();
    private final SortedMap<String, FileContent> onDisk = new TreeMap<>();
    private final List<ChangedFile> reportedByGit = new ArrayList<>();
    private final Map<String, LineEnding> checkout = new TreeMap<>();
    private int askedGit;

    /** A text with one kind of line ending. */
    private static FileContent text(String text, LineEnding ending) {
        return new FileContent(text + " with " + ending.label(), ending, text);
    }

    /** Bytes without one kind of line ending. */
    private static FileContent bytes(String bytes) {
        return new FileContent(bytes, null, null);
    }

    @Test
    void aFileThatStillExistsOutsideTheSourceSetIsNotADeletion() {
        WorkingTree tree = new WorkingTree("h", false, List.of(new ChangedFile("a", Status.MODIFIED)), new TreeMap<>());
        assertEquals(List.of(new ChangedFile("a", Status.EXCLUDED), new ChangedFile("b", Status.DELETED)),
                tree.comparedWith(Map.of("a", "1", "b", "2"), STORED, "b"::equals, Map::of).changes());
    }

    private WorkingTree compared() {
        return new WorkingTree("h", true, List.copyOf(reportedByGit), new TreeMap<>(Map.of("x", "1")), onDisk,
                new TreeSet<>(Set.of("local"))).comparedWith(recorded, STORED, path -> true, () -> {
                    askedGit++;
                    return checkout;
                });
    }

    private Map<String, Status> changes() {
        Map<String, Status> changes = new TreeMap<>();
        compared().changes().forEach(change -> changes.put(change.path(), change.status()));
        return changes;
    }

    @Test
    void sameBytesAreNoChangeAndNeedNoAnswerOfGit() {
        String binary = "src/main/resources/a.bin";
        String generated = "src/main/resources/generated.txt";
        recorded.put(FILE, text("a", LineEnding.CRLF).recorded(true, STORED));
        onDisk.put(FILE, text("a", LineEnding.CRLF));
        recorded.put(binary, bytes("1").recorded(false, STORED));
        onDisk.put(binary, bytes("1"));
        // A text that no checkout wrote when the baseline was recorded.
        recorded.put(generated, text("g", LineEnding.LF).recorded(false, STORED));
        onDisk.put(generated, text("g", LineEnding.LF));
        assertEquals(Map.of(), changes());
        assertEquals(0, askedGit);
    }

    @Test
    void fileThatOnlyOneSideHasWasAddedOrDeleted() {
        recorded.put(FILE, bytes("1").recorded(false, STORED));
        onDisk.put("src/main/resources/b.txt", bytes("1"));
        assertEquals(Map.of(FILE, Status.DELETED, "src/main/resources/b.txt", Status.ADDED), changes());
        assertEquals(0, askedGit);
    }

    @Test
    void otherBytesAreAChange() {
        String text = "src/main/resources/text.txt";
        recorded.put(FILE, bytes("1").recorded(false, STORED));
        onDisk.put(FILE, bytes("2"));
        recorded.put(text, text("one", LineEnding.LF).recorded(true, STORED));
        onDisk.put(text, text("another", LineEnding.LF));
        checkout.put(FILE, LineEnding.LF);
        checkout.put(text, LineEnding.LF);
        assertEquals(Map.of(FILE, Status.MODIFIED, text, Status.MODIFIED), changes());
        assertEquals(0, askedGit, "Git has nothing to say about other bytes");
    }

    /** Both files are what a checkout writes where they are: the baseline says so for its own, and Git for this. */
    @Test
    void sameTextWithTheOtherLineEndingIsNoChangeIfACheckoutWritesItSoHere() {
        String edited = "src/main/resources/edited.txt";
        String undecided = "src/main/resources/undecided.txt";
        for (String path : List.of(FILE, edited, undecided)) {
            recorded.put(path, text("a", LineEnding.LF).recorded(true, STORED));
            onDisk.put(path, text("a", LineEnding.CRLF));
        }
        checkout.put(FILE, LineEnding.CRLF);
        checkout.put(edited, LineEnding.LF);
        assertEquals(Map.of(edited, Status.MODIFIED, undecided, Status.MODIFIED), changes());
        assertEquals(1, askedGit, "once for all of them");
    }

    @Test
    void sameTextWithTheOtherLineEndingIsAChangeIfTheBaselineHadNoFileOfACheckout() {
        recorded.put(FILE, text("a", LineEnding.CRLF).recorded(false, STORED));
        onDisk.put(FILE, text("a", LineEnding.LF));
        checkout.put(FILE, LineEnding.LF);
        assertEquals(Map.of(FILE, Status.MODIFIED), changes());

        // Also where the digest of the bytes is the digest of the text.
        recorded.put(FILE, text("a", LineEnding.LF).recorded(false, STORED));
        onDisk.put(FILE, text("a", LineEnding.CRLF));
        checkout.put(FILE, LineEnding.CRLF);
        assertEquals(Map.of(FILE, Status.MODIFIED), changes());
        assertEquals(0, askedGit);
    }

    @Test
    void whatGitReportsStays() {
        recorded.put(FILE, bytes("1").recorded(false, STORED));
        onDisk.put(FILE, bytes("1"));
        reportedByGit.add(new ChangedFile(FILE, Status.MODIFIED));
        reportedByGit.add(new ChangedFile("README.md", Status.ADDED));
        reportedByGit.add(new ChangedFile("gone.txt", Status.DELETED));
        assertEquals(Map.of(FILE, Status.MODIFIED, "README.md", Status.ADDED, "gone.txt", Status.DELETED), changes());
    }

    /**
     * Git calls a file added if the commit of the baseline does not have it. The baseline can still have had it: Git
     * ignored it then. It is the file of then, so an existing test in it is no new test.
     */
    @Test
    void fileThatGitCallsAddedAndThatTheBaselineHadIsComparedByItsBytes() {
        recorded.put(FILE, text("a", LineEnding.LF).recorded(false, STORED));
        onDisk.put(FILE, text("b", LineEnding.LF));
        reportedByGit.add(new ChangedFile(FILE, Status.ADDED));
        assertEquals(Map.of(FILE, Status.MODIFIED), changes());
        onDisk.put(FILE, text("a", LineEnding.CRLF));
        assertEquals(Map.of(FILE, Status.MODIFIED), changes(), "no checkout wrote the file of the baseline");
        onDisk.put(FILE, text("a", LineEnding.LF));
        assertEquals(Map.of(), changes());
        assertEquals(0, askedGit);
    }

    @Test
    void theRestOfTheStateIsKept() {
        onDisk.put(FILE, bytes("1"));
        onDisk.put("local", bytes("2"));
        WorkingTree tree = compared();
        assertEquals("h", tree.headCommit());
        assertTrue(tree.dirty());
        assertEquals(Map.of("x", "1"), tree.digests());
        assertEquals(onDisk, tree.sourceFiles());
        assertEquals(Set.of("local"), tree.localFiles());
        assertEquals(List.of(new ChangedFile("local", Status.ADDED), new ChangedFile(FILE, Status.ADDED)),
                tree.changes());
        assertEquals(Map.of("local", "stored 2"), tree.localFileDigests(STORED));
    }

    /** One digest stands for the paths and the bytes of all files, and for nothing else. */
    @Test
    void digestOfTheSourceFilesIsThatOfPathsAndBytes() {
        onDisk.put(FILE, text("a", LineEnding.LF));
        String digest = compared().sourceFilesDigest(STORED);
        assertEquals(digest, compared().sourceFilesDigest(STORED));
        onDisk.put(FILE, text("a", LineEnding.CRLF));
        String other = compared().sourceFilesDigest(STORED);
        assertTrue(!digest.equals(other), "the same text with another line ending is other bytes");
        onDisk.put("src/main/resources/b.txt", onDisk.remove(FILE));
        assertTrue(!other.equals(compared().sourceFilesDigest(STORED)), "another path");
        assertTrue(!other.equals(compared().sourceFilesDigest(UnaryOperator.identity())), "another form of the digests");
    }
}
