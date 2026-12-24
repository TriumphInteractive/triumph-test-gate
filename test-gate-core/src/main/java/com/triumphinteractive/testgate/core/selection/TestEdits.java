package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.verify.TestSourceVerifier;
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
import java.util.function.Function;

/** Finds edits of existing test sources, helpers included, that do more than add tests. */
public final class TestEdits {

    private TestEdits() {
    }

    /**
     * @param base           baseline graph; also finds test sources outside of {@code testSourceDirs}
     * @param testSourceDirs repository-relative
     * @param verifiers      verifier for a path; without one, every edit is rejected
     * @return path to the reason why the edit is not append-only
     */
    public static SortedMap<String, String> weakened(Path root, GitRepository git, String baseCommit,
            List<ChangedFile> changes, DependencyGraph base, Collection<String> testSourceDirs,
            Function<String, Optional<TestSourceVerifier>> verifiers) throws IOException {
        Set<String> testSources = new HashSet<>();
        for (ClassInfo info : base.classes().values()) {
            if (info.testClass() && info.sourceFile() != null) {
                testSources.add(info.sourceFile());
            }
        }
        SortedMap<String, String> result = new TreeMap<>();
        for (ChangedFile change : changes) {
            String path = change.path();
            boolean existed = change.status() == ChangedFile.Status.MODIFIED
                    || change.status() == ChangedFile.Status.DELETED;
            boolean belowTests = testSourceDirs.stream().anyMatch(dir -> path.startsWith(dir + "/"));
            Optional<TestSourceVerifier> verifier = verifiers.apply(path);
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
                byte[] before = git.content(baseCommit, path)
                        .orElseThrow(() -> new GitException(path + " does not exist at " + baseCommit));
                verify(path, before, Files.readAllBytes(file), verifier.get()).ifPresent(why -> result.put(path, why));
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
