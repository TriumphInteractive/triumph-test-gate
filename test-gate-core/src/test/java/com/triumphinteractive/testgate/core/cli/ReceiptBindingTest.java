package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.GitRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A receipt belongs to one plan of one project, and says so. */
class ReceiptBindingTest {

    private static Path template;

    @TempDir
    Path temp;

    private EngineProject project;

    @BeforeAll
    static void createTemplate(@TempDir Path shared) throws Exception {
        template = shared.toRealPath().resolve("repo");
        new EngineProject(template).createWithBaseline();
    }

    @BeforeEach
    void copyTemplate() throws Exception {
        project = EngineProject.copyOf(template, temp.toRealPath().resolve("repo"));
    }

    private void refusesReceipt(Map<String, Object> request, String code) throws Exception {
        project.expect(2, "check-receipt", request);
        assertTrue(project.errors.startsWith(code + ": "), project.errors);
        assertEquals(1, project.errors.strip().lines().count(), project.errors);
        assertEquals("", project.output);
    }

    /**
     * Plan B (everything) takes the place of plan A (one test) while {@code verify} for A is at work, as a second
     * build in the same directory would do it. Only the tests of A ran. Whatever the receipt says, it must not be
     * accepted for B.
     */
    @Test
    void planThatIsReplacedDuringVerificationGetsNoReceipt() throws Exception {
        project.repo.write("src/main/java/p/Adder.java", EngineProject.adder("b + a"));
        project.repo.commit();
        project.graph();
        Map<String, Object> everything = project.planRequest();
        everything.put("forceFull", true);
        project.expect(0, "plan", everything);
        Map<String, Object> planB = project.json("build/selection.json");
        Path selection = project.root.resolve("build/selection.json");
        Path waiting = Files.copy(selection, selection.resolveSibling("selection-b.json"));
        Map<String, Object> planA = project.plan();
        assertEquals(Map.of(":test", List.of("p.AdderTest")), planA.get("selectedTests"));
        String digestOfA = Digests.sha256(selection);
        project.clearResults();
        project.report("AdderTest", "one()");

        // The working tree is compared after the plan was read and before the receipt is written.
        Thread verifier = Thread.currentThread();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Thread writer = Thread.ofPlatform().start(() -> {
            long end = System.nanoTime() + 60_000_000_000L;
            while (System.nanoTime() < end) {
                if (Arrays.stream(verifier.getStackTrace())
                        .anyMatch(frame -> frame.getClassName().startsWith(GitRepository.class.getName()))) {
                    try {
                        Files.move(waiting, selection, StandardCopyOption.REPLACE_EXISTING);
                    } catch (Exception e) {
                        failure.set(e);
                    }
                    return;
                }
            }
            failure.set(new IllegalStateException("verify never compared the working tree"));
        });
        project.expect(0, "verify", project.verifyRequest());
        writer.join();
        assertEquals(null, failure.get());

        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals(planB.get("planId"), project.json("build/selection.json").get("planId"), "B is on disk now");
        assertEquals(planA.get("planId"), receipt.get("planId"));
        assertEquals(digestOfA, receipt.get("selectionSha256"), "the digest of the plan that was verified");
        assertNotEquals(planB.get("planId"), receipt.get("planId"));
        refusesReceipt(project.checkReceiptRequest(), "PLAN_MISMATCH");
    }

    /** A receipt whose members do not fit the plan that it names, as a mix-up while writing would leave it. */
    @Test
    void receiptThatContradictsItsPlanIsRefused() throws Exception {
        project.plan();
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        project.expect(0, "check-receipt", project.checkReceiptRequest());
        Map<String, Object> written = project.json("build/receipt.json");

        for (Map.Entry<String, Object> other : Map.<String, Object>of("planId", "another-plan", "decision", "FULL",
                "mode", "preflight", "commitSha", "0".repeat(40), "dirty", true).entrySet()) {
            Map<String, Object> receipt = new TreeMap<>(written);
            receipt.keySet().removeAll(List.of("seal", "sealAlgorithm"));
            receipt.put(other.getKey(), other.getValue());
            CanonicalJson.writeFile(project.root.resolve("build/receipt.json"),
                    Seal.fromEnvironment(Map.of()).seal(receipt));
            Map<String, Object> request = project.checkReceiptRequest();
            request.put("head", other.getKey().equals("commitSha") ? "0".repeat(40) : null);
            request.put("allowDirty", true);
            request.put("modes", List.of("authoritative", "preflight"));
            refusesReceipt(request, "PLAN_MISMATCH");
            assertTrue(project.errors.contains("'" + other.getKey() + "'"), project.errors);
        }
    }

    /** Two projects of one build have the same commit. The receipt of one says nothing about the other. */
    @Test
    void receiptOfAnotherProjectOfTheBuildIsRefused() throws Exception {
        project.repo.write("other/build.gradle", "// a second project\n");
        project.repo.commit();
        project.graph();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        assertEquals("", project.json("build/selection.json").get("project"));
        assertEquals("", project.json("build/receipt.json").get("project"));
        project.expect(0, "check-receipt", project.checkReceiptRequest());

        Map<String, Object> request = project.checkReceiptRequest();
        Map<String, Object> other = new TreeMap<>(CanonicalJson.object(request.get("project"), "project"));
        other.put("projectDir", project.path("other"));
        other.put("testClassDirs", Map.of(":other:test", List.of(project.path("other/build/classes/test"))));
        request.put("project", other);
        refusesReceipt(request, "RECEIPT_PROJECT");
        assertEquals("RECEIPT_PROJECT: The receipt is for the project in the root directory of the repository, and "
                + "this check is for the project in other.", project.errors.strip());
    }

    @Test
    void planOfAnotherProjectIsNotVerified() throws Exception {
        project.repo.write("other/build.gradle", "// a second project\n");
        project.repo.commit();
        project.graph();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        Map<String, Object> request = project.verifyRequest();
        Map<String, Object> other = new TreeMap<>(CanonicalJson.object(request.get("project"), "project"));
        other.put("projectDir", project.path("other"));
        request.put("project", other);
        project.expect(2, "verify", request);
        assertEquals("WRONG_PROJECT: The tests were selected for the project in the root directory of the repository, "
                + "and this run is for the project in other.", project.errors.strip());
        assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
    }
}
