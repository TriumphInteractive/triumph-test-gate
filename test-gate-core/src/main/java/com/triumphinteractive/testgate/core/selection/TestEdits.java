package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.verify.ProjectClasses;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifiers;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/** Finds edits of existing test sources, helpers included, that do more than add tests. */
public final class TestEdits {

    private TestEdits() {
    }

    /**
     * @param base           baseline graph; also finds test sources outside of {@code testSourceDirs}
     * @param head           graph of the working tree
     * @param testSourceDirs repository-relative
     * @return path to the reason why the edit is not append-only
     */
    public static SortedMap<String, String> weakened(Path root, GitRepository git, String baseCommit,
            List<ChangedFile> changes, DependencyGraph base, DependencyGraph head,
            Collection<String> testSourceDirs) throws IOException {
        Set<String> testSources = new HashSet<>();
        for (ClassInfo info : base.classes().values()) {
            if (info.testClass() && info.sourceFile() != null) {
                testSources.add(info.sourceFile());
            }
        }
        ProjectClasses classes = ProjectClasses.of(base, head);
        List<ChangedClass> changedClasses = ChangedClass.between(base, head);
        Set<String> sourcesOfChangedClasses = new HashSet<>();
        changedClasses.forEach(changed -> sourcesOfChangedClasses.addAll(changed.sources()));
        // A changed class whose source is unknown may come from any file.
        boolean allSourcesKnown = changedClasses.stream().noneMatch(changed -> changed.sources().isEmpty());
        Set<String> sourcesOfClasses = ImpactGraph.sources(head);
        SortedMap<String, String> result = new TreeMap<>();
        for (ChangedFile change : changes) {
            String path = change.path();
            boolean existed = change.status() == ChangedFile.Status.MODIFIED
                    || change.status() == ChangedFile.Status.DELETED;
            boolean belowTests = testSourceDirs.stream().anyMatch(dir -> path.startsWith(dir + "/"));
            Optional<TestSourceVerifier> verifier = TestSourceVerifiers.forFile(path, classes);
            if (!existed || !testSources.contains(path)
                    && !(belowTests && (ImpactGraph.isJvmSource(path) || verifier.isPresent()))) {
                continue;
            }
            Path file = root.resolve(path);
            if (change.status() == ChangedFile.Status.DELETED) {
                result.put(path, "it was deleted or renamed.");
            } else if (verifier.isEmpty()) {
                result.put(path, "there is no verifier for this language.");
            } else if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                result.put(path, "it is not a regular file any more.");
            } else {
                Optional<byte[]> before = git.content(baseCommit, path);
                if (before.isPresent()) {
                    verify(path, before.get(), Files.readAllBytes(file), verifier.get())
                            .ifPresent(why -> result.put(path, why));
                } else if (!allSourcesKnown || sourcesOfChangedClasses.contains(path)
                        || !sourcesOfClasses.contains(path)) {
                    // Generated sources are an everyday case. With the same classes, no test is another one.
                    result.put(path, "Git does not track it, so its earlier text is unknown, and its classes are not "
                            + "the same.");
                }
            }
        }
        return result;
    }

    private static Optional<String> verify(String path, byte[] before, byte[] after, TestSourceVerifier verifier) {
        try {
            TestSourceVerifier.Verdict verdict = verifier.verify(path, text(before), text(after));
            return verdict.appendOnly() ? Optional.empty() : Optional.of(verdict.reason());
        } catch (CharacterCodingException e) {
            return Optional.of("it is not valid UTF-8.");
        }
    }

    /** Git may convert line ends on checkout, so they do not count. */
    private static String text(byte[] content) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString().replace("\r\n", "\n");
    }
}
