package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.selection.ChangedFile.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** What the source directories add to the changes that Git reports. */
class WorkingTreeTest {

    private static final String FILE = "src/main/resources/a.txt";

    private final SortedMap<String, String> recorded = new TreeMap<>();
    private final SortedMap<String, String> onDisk = new TreeMap<>();
    private final Set<String> notFromCheckout = new TreeSet<>();
    private final List<ChangedFile> reportedByGit = new ArrayList<>();
    private final Map<String, String> checkout = new TreeMap<>();
    private final List<List<String>> askedGit = new ArrayList<>();

    /** The baseline keeps a digest in a form of its own, here with a prefix. */
    private void recorded(String path, String digest) {
        recorded.put(path, "stored " + digest);
    }

    private WorkingTree compared() {
        return new WorkingTree("h", true, List.copyOf(reportedByGit), new TreeMap<>(Map.of("x", "1")), onDisk,
                new TreeSet<>(Set.of("local"))).comparedWith(recorded, notFromCheckout, digest -> "stored " + digest,
                        paths -> {
                            askedGit.add(List.copyOf(paths));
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
        recorded(FILE, "1");
        onDisk.put(FILE, "1");
        assertEquals(Map.of(), changes());
        assertEquals(List.of(), askedGit);
    }

    @Test
    void fileThatOnlyOneSideHasWasAddedOrDeleted() {
        recorded(FILE, "1");
        onDisk.put("src/main/resources/b.txt", "1");
        assertEquals(Map.of(FILE, Status.DELETED, "src/main/resources/b.txt", Status.ADDED), changes());
        assertEquals(List.of(), askedGit);
    }

    /** No commit says what such a file was, so only its bytes do. */
    @Test
    void otherBytesOfAFileThatWasNotWhatACheckoutWritesAreAChange() {
        recorded(FILE, "1");
        onDisk.put(FILE, "2");
        notFromCheckout.add(FILE);
        checkout.put(FILE, "2");
        assertEquals(Map.of(FILE, Status.MODIFIED), changes());
        assertEquals(List.of(), askedGit);
    }

    /** Git reports no change, so the content is that of the commit, and a checkout decides about the bytes. */
    @Test
    void otherBytesAreNoChangeIfACheckoutOfTheBaselineWritesThemHere() {
        String edited = "src/main/resources/edited.txt";
        String undecided = "src/main/resources/undecided.txt";
        for (String path : List.of(FILE, edited, undecided)) {
            recorded(path, "unix");
            onDisk.put(path, "windows");
        }
        checkout.put(FILE, "windows");
        checkout.put(edited, "unix");
        assertEquals(Map.of(edited, Status.MODIFIED, undecided, Status.MODIFIED), changes());
        assertEquals(List.of(List.of(FILE, edited, undecided)), askedGit, "once, and only about these files");
    }

    @Test
    void whatGitReportsStays() {
        recorded(FILE, "1");
        onDisk.put(FILE, "1");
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
        recorded(FILE, "1");
        onDisk.put(FILE, "2");
        reportedByGit.add(new ChangedFile(FILE, Status.ADDED));
        assertEquals(Map.of(FILE, Status.MODIFIED), changes());
        onDisk.put(FILE, "1");
        assertEquals(Map.of(), changes());
        assertEquals(List.of(), askedGit);
    }

    @Test
    void theRestOfTheStateIsKept() {
        onDisk.put(FILE, "1");
        WorkingTree tree = compared();
        assertEquals("h", tree.headCommit());
        assertTrue(tree.dirty());
        assertEquals(Map.of("x", "1"), tree.digests());
        assertEquals(onDisk, tree.sourceFiles());
        assertEquals(Set.of("local"), tree.localFiles());
        assertEquals(List.of(new ChangedFile(FILE, Status.ADDED)), tree.changes());
    }
}
