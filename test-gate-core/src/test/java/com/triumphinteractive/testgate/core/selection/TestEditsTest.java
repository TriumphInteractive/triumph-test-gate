package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestEditsTest {

    private static final String SPEC = "src/test/groovy/p/ChildSpec.groovy";
    private static final String SPEC_METADATA = "org/spockframework/runtime/model/SpecMetadata";
    private static final String SOURCE = "package p\nclass ChildSpec extends BaseSpec {\n    def \"a b\"() { expect: 1 }\n%s}\n";

    @TempDir
    Path root;

    private TemporaryRepository repo;
    private String commit;

    @BeforeEach
    void commitSpecification() throws Exception {
        repo = new TemporaryRepository(root);
        repo.write(SPEC, SOURCE.formatted(""));
        commit = repo.commit();
        repo.write(SPEC, SOURCE.formatted("    def \"c d\"() { expect: 1 }\n"));
    }

    @Test
    void featureOfASpecificationWithAProjectBaseClassIsAppendOnly() throws Exception {
        assertEquals(Set.of(), weakened(SPEC_METADATA, SPEC_METADATA));
    }

    @Test
    void featureOfAClassThatSpockDidNotCompileIsNot() throws Exception {
        assertEquals(Set.of(SPEC), weakened("org/junit/jupiter/api/Tag", "org/junit/jupiter/api/Tag"));
    }

    @Test
    void onlyTheClassesOfTheWorkingTreeProveASpecification() throws Exception {
        assertEquals(Set.of(SPEC), weakened(SPEC_METADATA, "org/junit/jupiter/api/Tag"));
    }

    private Set<String> weakened(String baseAnnotation, String headAnnotation) throws Exception {
        return TestEdits.weakened(root, GitRepository.open(root), commit,
                List.of(new ChangedFile(SPEC, ChangedFile.Status.MODIFIED)), graph(baseAnnotation).data(commit),
                graph(headAnnotation).data(null), List.of("src/test/groovy")).keySet();
    }

    private static GraphFixture graph(String annotation) {
        return new GraphFixture().put("p/ChildSpec", SPEC, true).supertypes("p/ChildSpec", "p/BaseSpec")
                .annotate("p/ChildSpec", annotation);
    }
}
