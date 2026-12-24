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

    @Test
    void inheritedOrderAllowsAFeatureOnlyAtTheEnd() throws Exception {
        GraphFixture graph = graph(SPEC_METADATA).put("p/BaseSpec", "src/test/groovy/p/BaseSpec.groovy", true)
                .annotate("p/BaseSpec", "spock/lang/Stepwise");
        assertEquals(Set.of(), weakened(SPEC, graph));
        repo.write(SPEC, SOURCE.formatted("").replace("    def", "    def \"c d\"() { expect: 1 }\n    def"));
        assertEquals(Set.of(SPEC), weakened(SPEC, graph));
        assertEquals(Set.of(), weakened(SPEC, graph(SPEC_METADATA)));
    }

    @Test
    void javaTestWithAProjectBaseClassIsAppendOnlyUnlessItMeetsAnInheritedMethod() throws Exception {
        String path = "src/test/java/p/OrderTest.java";
        String source = "package p;\nclass OrderTest extends IntegrationTest {\n    @org.junit.jupiter.api.Test void old() { }\n%s}\n";
        repo.write(path, source.formatted(""));
        commit = repo.commit();
        repo.write(path, source.formatted("    @org.junit.jupiter.api.Test void added() { }\n"));
        for (String method : List.of("prepare", "added")) {
            GraphFixture graph = new GraphFixture().put("p/OrderTest", path, true, "old()V=1")
                    .supertypes("p/OrderTest", "p/IntegrationTest")
                    .put("p/IntegrationTest", "src/test/java/p/IntegrationTest.java", true, method + "()V=1")
                    .annotate("p/IntegrationTest", "org/springframework/boot/test/context/SpringBootTest");
            assertEquals(method.equals("added") ? Set.of(path) : Set.of(), weakened(path, graph));
        }
    }

    private Set<String> weakened(String path, GraphFixture graph) throws Exception {
        return TestEdits.weakened(root, GitRepository.open(root), commit,
                List.of(new ChangedFile(path, ChangedFile.Status.MODIFIED)), graph.data(commit), graph.data(null),
                List.of("src/test/groovy", "src/test/java")).keySet();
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
