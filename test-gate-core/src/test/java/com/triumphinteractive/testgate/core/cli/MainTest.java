package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.nio.file.ExtendedOpenOption;
import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.receipt.Seal;
import com.triumphinteractive.testgate.core.selection.TemporaryRepository;
import com.triumphinteractive.testgate.proof.ThrowawayGit;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

class MainTest {

    private static final String ADDER = "src/main/java/p/Adder.java";
    private static final String ADDER_TEST = "src/test/java/p/AdderTest.java";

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

    private void changeAdder() throws Exception {
        project.repo.write(ADDER, EngineProject.adder("b + a"));
        project.graph();
    }

    private void failsVerification(String code) throws Exception {
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.contains(code + ": "), project.errors);
        assertEquals("FAILED", project.json("build/receipt.json").get("outcome"));
    }

    @Test
    void changingTheBaselineGraphAfterPlanningRefusesTheRun() throws Exception {
        project.plan();
        project.clearResults();
        Path graph = project.root.resolve(".test-gate/baseline/graph.json");
        Files.writeString(graph, "{}");
        failsVerification("BASELINE_CHANGED");
        Files.delete(graph);
        failsVerification("BASELINE_CHANGED");
    }

    @Test
    void scopedRunFromPlanToReceipt() throws Exception {
        assertEquals("SCOPED", project.plan().get("decision"));
        assertEquals("SCOPED: 0 of 2 test classes (0.0%)", project.output.strip());

        changeAdder();
        project.repo.write("README.md", "# Changed\n");
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("SCOPED: 1 of 2 test classes (50.0%)", "  p.AdderTest", "  Why each was chosen: testReasons "
                + "in " + project.root.resolve("build/selection.json")), project.output.strip().lines().toList());
        assertEquals(Map.of(":test", List.of("p.AdderTest")), selection.get("selectedTests"));
        assertEquals(true, selection.get("dirty"));
        String first = Files.readString(project.root.resolve("build/selection.json"));
        project.plan();
        assertNotEquals(first, Files.readString(project.root.resolve("build/selection.json")));

        project.clearResults();
        project.report("AdderTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        Map<String, Object> receipt = project.json("build/receipt.json");
        assertEquals("RUN", receipt.get("type"));
        assertEquals("PASSED", receipt.get("outcome"));
        assertTrue(Seal.fromEnvironment(Map.of()).check(receipt).isEmpty());
        assertEquals("origin/main", receipt.get("baseRef"));
    }

    /** Reads every class file of the production code with ASM and checks what is in them. */
    private static String classFileReader(String... expected) {
        return """
                package p;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.Set;
                import java.util.TreeSet;
                import org.junit.jupiter.api.Test;
                import org.objectweb.asm.ClassReader;
                import org.objectweb.asm.ClassVisitor;
                import org.objectweb.asm.Label;
                import org.objectweb.asm.MethodVisitor;
                import org.objectweb.asm.Opcodes;
                class UpperTest {
                    @Test void one() throws Exception {
                        new Upper().of("x");
                        Path classes = Path.of(Upper.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                        Set<String> found = new TreeSet<>();
                        try (var files = Files.list(classes.resolve("p"))) {
                            for (Path file : files.toList()) {
                                new ClassReader(Files.readAllBytes(file)).accept(new ClassVisitor(Opcodes.ASM9) {
                                    private String type;
                                    @Override public void visit(int version, int access, String name, String signature,
                                            String superName, String[] interfaces) {
                                        type = name.substring(2);
                                    }
                                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                            String signature, String[] exceptions) {
                                        found.add(type + "." + name);
                                        return new MethodVisitor(Opcodes.ASM9) {
                                            @Override public void visitLineNumber(int line, Label start) {
                                                if (line > 3) {
                                                    throw new AssertionError(type + " has code in line " + line);
                                                }
                                            }
                                        };
                                    }
                                }, 0);
                            }
                        }
                        if (!found.equals(Set.of(EXPECTED))) {
                            throw new AssertionError("The classes have " + found);
                        }
                    }
                }
                """.replace("EXPECTED", "\"" + String.join("\", \"", expected) + "\"");
    }

    private static final String ADDER_WITH_SPARE =
            "package p;\npublic class Adder {\n    public int add(int a, int b) { return Spare.same(a) + b; }\n}\n";
    private static final String UPPER_TEST = EngineProject.UPPER_TEST;

    private void readerIsSelected(String failure, String changed, String... selected) throws Exception {
        Map<String, Object> selection = project.planAfterUpperTestBroke(failure);
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of(selected)), selection.get("selectedTests"));
        Map<String, Object> reason = CanonicalJson.object(
                CanonicalJson.object(selection.get("testReasons"), "testReasons").get("p.UpperTest"), "reason");
        assertEquals("DEPENDENCY_CHANGED", reason.get("code"));
        assertEquals("It reads the classes of the project, and " + changed + " changed.", reason.get("message"));

        project.restoreSources();
        assertEquals(null, project.runTest("UpperTest"));
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));
    }

    /**
     * The test refers to Upper only. It is run for real after each edit of other classes, and it fails each time, so
     * the plan has to contain it.
     */
    @Test
    void testThatReadsClassFilesRunsForEveryChangeThatItCanSee() throws Exception {
        project.repo.write("src/main/java/p/Spare.java",
                "package p;\npublic class Spare { static int same(int a) { return a; } }\n");
        project.repo.write(ADDER, ADDER_WITH_SPARE);
        project.recordUpperTest(classFileReader("Adder.<init>", "Adder.add", "Spare.<init>", "Spare.same", "Upper.<init>",
                "Upper.of"));

        // Formatting: every class is the same for the gate, but the line numbers in the class file are not.
        project.repo.write(ADDER, "\n\n" + ADDER_WITH_SPARE);
        readerIsSelected("Adder has code in line 4", ADDER, "p.UpperTest");

        project.repo.write(ADDER, ADDER_WITH_SPARE.replace("\n}\n", " int more() { return 1; }\n}\n"));
        readerIsSelected("The classes have [Adder.<init>, Adder.add, Adder.more,", "p.Adder", "p.AdderTest",
                "p.UpperTest");

        project.repo.write("src/main/java/p/Extra.java",
                "package p;\npublic class Extra { static int same(int a) { return a; } }\n");
        project.repo.write(ADDER, ADDER_WITH_SPARE.replace("Spare.same(a)", "Spare.same(Extra.same(a))"));
        readerIsSelected("Extra.same", "p.Adder", "p.AdderTest", "p.UpperTest");

        project.repo.delete("src/main/java/p/Spare.java");
        project.repo.write(ADDER, EngineProject.adder("a + b"));
        readerIsSelected("The classes have [Adder.<init>, Adder.add, Upper.<init>, Upper.of]", "p.Adder",
                "p.AdderTest", "p.UpperTest");

        Map<String, Object> request = project.with("headGraph", project.path("build/graph.json"));
        request.put("baseline", project.planRequest().get("baseline"));
        request.put("file", ADDER);
        request.put("test", "p.UpperTest");
        project.expect(0, "explain", request);
        assertEquals("file:" + ADDER + " -> route:project-classes -> class:p/UpperTest -> test:p.UpperTest",
                project.output.strip());
        request.put("test", null);
        project.expect(0, "explain", request);
        assertEquals(List.of(ADDER + " can affect 2 test classes", "  class:p/Adder -> test:p.AdderTest",
                "  file:" + ADDER + " -> route:project-classes -> class:p/UpperTest -> test:p.UpperTest"),
                project.output.lines().toList());
        request.put("file", "README.md");
        request.put("test", "p.UpperTest");
        project.expect(0, "explain", request);
        assertEquals("No path from README.md to p.UpperTest", project.output.strip());
        request.put("file", null);
        project.expect(0, "explain", request);
        assertEquals("p.UpperTest also reads the classes of the project, so every changed class and every changed "
                + "source file of a class selects it.", project.output.lines().toList().getLast());
    }

    /** Lists the classes of the package with JUnit, as a test of conventions does, and fails if one is final. */
    private static String packageLister(String finder) {
        return """
                package p;
                import java.util.List;
                import java.util.function.Predicate;
                import org.junit.jupiter.api.Test;
                import org.junit.platform.commons.support.ReflectionSupport;
                class UpperTest {
                    interface Finder {
                        List<Class<?>> find(String name, Predicate<Class<?>> type, Predicate<String> className);
                    }
                    @Test @SuppressWarnings("unchecked") void one() {
                        new Upper().of("x");
                        FINDER
                        List<Class<?>> found = finder.find("p",
                                type -> java.lang.reflect.Modifier.isFinal(type.getModifiers()), name -> true);
                        if (!found.isEmpty()) {
                            throw new AssertionError("final classes " + found);
                        }
                    }
                }
                """.replace("FINDER", finder);
    }

    /**
     * The call that lists the classes is not always an instruction of its own: a method reference names the method
     * in the arguments of a bootstrap method, and reflection names it in a string.
     */
    @Test
    void listingOfClassesThroughAMethodReferenceOrByNameIsFound() throws Exception {
        for (String finder : List.of("Finder finder = ReflectionSupport::findAllClassesInPackage;", """
                Finder finder = (name, type, className) -> {
                    try {
                        return (List<Class<?>>) ReflectionSupport.class.getMethod("findAllClassesInPackage",
                                String.class, Predicate.class, Predicate.class).invoke(null, name, type, className);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                };""")) {
            project.recordUpperTest(packageLister(finder));
            project.repo.write(ADDER, EngineProject.adder("a + b").replace("public class", "public final class"));
            Map<String, Object> selection = project.planAfterUpperTestBroke("final classes [class p.Adder]");
            assertEquals("SCOPED", selection.get("decision"), project.output);
            assertEquals(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")), selection.get("selectedTests"), finder);
            project.restoreSources();
        }
    }

    /** Scans the package of the project with Spring, as a test with a context of the application does. */
    private static final String COMPONENT_SCAN = EngineProject.test("Upper", "one", """
            new Upper().of("x");
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext("p")) {
                var beans = java.util.Arrays.stream(context.getBeanDefinitionNames())
                        .filter(name -> !name.startsWith("org.springframework.")).sorted().toList();
                if (!beans.isEmpty()) {
                    throw new AssertionError("Spring found the beans " + beans);
                }
            }""");

    private void scanFindsABean(String failure, String visibleThrough) throws Exception {
        Map<String, Object> selection = project.planAfterUpperTestBroke(failure);
        assertEquals(List.of("FRAMEWORK_CLASS_CHANGED"), EngineProject.codes(selection), project.output);
        assertEquals("FULL", selection.get("decision"));
        assertTrue(project.output.contains("frameworks can see it through " + visibleThrough + "."), project.output);
        project.restoreSources();
        assertEquals(null, project.runTest("UpperTest"));
    }

    /**
     * A test class is on the class path of every other test. Spring takes it for a bean if it carries a stereotype,
     * which breaks a test that the new class does not refer to.
     */
    @Test
    void testClassThatComponentScanningTakesForABeanEscalates() throws Exception {
        project.recordUpperTest(COMPONENT_SCAN);

        project.repo.write("src/test/java/p/ExtraTest.java", """
                package p;
                @jakarta.inject.Named("extra")
                class ExtraTest {
                    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager manager;
                    @org.junit.jupiter.api.Test void one() { }
                }
                """);
        scanFindsABean("Spring found the beans [extra]", "jakarta.inject.Named");

        project.repo.write("src/test/java/p/ExtraTest.java", """
                package p;
                @jakarta.inject.Named
                class ExtraTest {
                    @org.junit.jupiter.api.Test void one() { }
                }
                """);
        scanFindsABean("Spring found the beans [extraTest]", "jakarta.inject.Named");

        // A configuration inside of a test: a scan without the filter of Spring Boot takes it.
        project.repo.write("src/test/java/p/ExtraTest.java", """
                package p;
                class ExtraTest {
                    @org.junit.jupiter.api.Test void one() { }
                    @org.springframework.boot.test.context.TestConfiguration
                    static class Beans { }
                }
                """);
        scanFindsABean("Spring found the beans [extraTest.Beans]",
                "org.springframework.boot.test.context.TestConfiguration");
    }

    /** The other side: what only configures a test does not make it a bean, and the scan proves it. */
    @Test
    void testClassThatOnlyConfiguresItselfIsNoBeanAndStaysScoped() throws Exception {
        project.recordUpperTest(COMPONENT_SCAN);
        project.repo.write("src/test/java/p/WiredTest.java", """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                import org.springframework.beans.factory.annotation.Autowired;
                @org.springframework.context.annotation.Import(Upper.class)
                @org.springframework.boot.test.context.SpringBootTest
                class WiredTest {
                    @Autowired Upper upper;
                    @jakarta.inject.Inject Adder adder;
                    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager manager;
                    @Test void one() { }
                    @Nested class More {
                        @Autowired Upper upper;
                        @Test void two() { new Object() { @Autowired Upper inner; }.toString(); }
                    }
                }
                """);
        project.graph();
        assertEquals(null, project.runTest("UpperTest"));
        Map<String, Object> selection = project.plan();
        assertEquals("SCOPED", selection.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.WiredTest")), selection.get("selectedTests"));
    }

    private void refusesReceipt(Map<String, Object> request, String code) throws Exception {
        project.expect(2, "check-receipt", request);
        assertTrue(project.errors.startsWith(code + ": "), project.errors);
        assertEquals(1, project.errors.strip().lines().count(), project.errors);
        assertEquals("", project.output);
    }

    @Test
    void receiptOfARunIsCheckedForARelease() throws Exception {
        project.repo.write(ADDER, EngineProject.adder("b + a"));
        project.repo.commit();
        project.graph();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        String head = ThrowawayGit.head(project.root);

        Map<String, Object> request = project.checkReceiptRequest();
        project.expect(0, "check-receipt", request);
        assertEquals(List.of("Receipt accepted: PASSED, mode authoritative, commit " + head
                + ", decision SCOPED, seal sha256",
                "Note: The seal is a plain digest. It shows that the file is intact, not who wrote it."),
                project.output.strip().lines().toList());
        request.remove("head");
        request.remove("allowDirty");
        project.expect(0, "check-receipt", request);
        request.put("head", head);
        project.expect(0, "check-receipt", request);

        request.put("head", "0".repeat(40));
        refusesReceipt(request, "RECEIPT_COMMIT");
        request.put("head", head);
        request.put("modes", List.of("shadow", "preflight"));
        refusesReceipt(request, "RECEIPT_MODE");
        request.put("modes", List.of("authoritative"));
        request.put("requireSealed", true);
        refusesReceipt(request, "RECEIPT_NOT_KEYED");

        for (List<String> modes : List.of(List.<String>of(), List.of("authoritative", "release"))) {
            request.put("modes", modes);
            project.expect(4, "check-receipt", request);
            assertTrue(project.errors.startsWith("Configuration error (modes): "), project.errors);
        }
        request.put("modes", List.of("authoritative"));

        project.environment.put(Seal.KEY_VARIABLE, "key of the release");
        refusesReceipt(request, "RECEIPT_NOT_KEYED");
        // A plan belongs to the seal that it was made with, so a key cannot be added for the verification alone.
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("SEAL_CHANGED: The tests were selected with no seal key, and this run has one. Both need the "
                + "same value of TEST_GATE_SEAL_KEY.", project.errors.strip());
        // The baseline has no seal with this key, so everything runs.
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        // The same results with another key, or with none, belong to no plan.
        project.environment.put(Seal.KEY_VARIABLE, "another key");
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("SEAL_CHANGED: The tests were selected with a seal key, and this run has another one. Both need "
                + "the same value of TEST_GATE_SEAL_KEY.", project.errors.strip());
        project.environment.clear();
        project.expect(2, "verify", project.verifyRequest());
        assertEquals("SEAL_CHANGED: The tests were selected with a seal key, and this run has none. Both need the "
                + "same value of TEST_GATE_SEAL_KEY.", project.errors.strip());
        project.environment.put(Seal.KEY_VARIABLE, "key of the release");
        project.expect(0, "verify", project.verifyRequest());
        project.expect(0, "check-receipt", request);
        assertEquals("Receipt accepted: PASSED, mode authoritative, commit " + head
                + ", decision FULL, seal hmac-sha256", project.output.strip());
        project.environment.clear();
        refusesReceipt(request, "RECEIPT_SEAL");
        project.environment.put(Seal.KEY_VARIABLE, "key of the release");

        Files.writeString(project.root.resolve("build/selection.json"), "{}");
        refusesReceipt(request, "PLAN_MISMATCH");
        Files.delete(project.root.resolve("build/receipt.json"));
        refusesReceipt(request, "RECEIPT_MISSING");
    }

    @Test
    void committedBaselineIsNotAChange() throws Exception {
        project.repo.commit();
        project.graph();
        Map<String, Object> selection = project.plan();
        assertEquals("SCOPED", selection.get("decision"));
        assertEquals(false, selection.get("dirty"));
        assertNotEquals(selection.get("baseCommit"), selection.get("headCommit"));
    }

    @Test
    void editOfAnAlreadyDirtyFileAfterThePlanFails() throws Exception {
        changeAdder();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.repo.write(ADDER, EngineProject.adder("a - b"));
        failsVerification("WORKING_TREE_CHANGED");
    }

    /**
     * Git itself calls this submodule clean, because a flag in its index hides the edit. The plan runs everything, and
     * a second edit in it after the plan does not get a receipt.
     */
    @Test
    void editInsideASubmoduleIsFullAndALaterOneFailsVerification() throws Exception {
        TemporaryRepository library = new TemporaryRepository(temp.toRealPath().resolve("library"));
        library.write("value.txt", "1\n");
        library.commit();
        project.repo.git("-c", "core.autocrlf=false", "submodule", "add", "-q", library.root.toUri().toString(), "lib");
        project.repo.commit();
        project.graph();
        project.shard("Adder", "Upper");
        project.expect(0, "merge", project.mergeRequest());
        Map<String, Object> clean = project.plan();
        assertEquals("SCOPED", clean.get("decision"), project.output);
        assertEquals(false, clean.get("dirty"));

        project.repo.git("-C", "lib", "update-index", "--assume-unchanged", "value.txt");
        project.repo.write("lib/value.txt", "2\n");
        assertEquals("", project.repo.git("-C", "lib", "status", "--porcelain"), "Git itself does not see the edit");
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("UNMAPPED_FILE"), EngineProject.codes(selection), project.output);
        assertTrue(project.output.startsWith("FULL: UNMAPPED_FILE: Nothing is known about what depends on lib."),
                project.output);
        assertEquals(true, selection.get("dirty"));

        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        project.repo.write("lib/value.txt", "3\n");
        failsVerification("WORKING_TREE_CHANGED");
    }

    @Test
    void commitAfterThePlanFails() throws Exception {
        changeAdder();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.repo.commit();
        failsVerification("HEAD_CHANGED");
    }

    @Test
    void reportOfAnEarlierPlanFails() throws Exception {
        changeAdder();
        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        project.plan();
        failsVerification("STALE_EXECUTION");
    }

    @Test
    void newTestDoesNotReplaceAMissingOldOne() throws Exception {
        project.repo.write(ADDER_TEST, EngineProject.test("Adder", "one", "new Adder().add(1, 2);")
                .replaceFirst("}\n}", "}\n    @Test void two() { }\n}"));
        project.graph();
        assertEquals(Map.of(":test", List.of("p.AdderTest")), project.plan().get("selectedTests"));
        project.clearResults();
        project.report("AdderTest", "two()");
        failsVerification("FEWER_TESTS");
        project.report("AdderTest", "one()", "two()");
        project.expect(0, "verify", project.verifyRequest());
    }

    @Test
    void editingAnExistingKotlinTestWarnsUnlessAppendOnlyEditsAreEnforced() throws Exception {
        String source = "src/test/kotlin/p/AdderTest.kt";
        project.testSourceDirs.add("src/test/kotlin");
        project.repo.delete(ADDER_TEST);
        writeKotlinTest(source, "one");
        project.repo.commit();
        project.expect(0, "graph", project.graphRequest());
        project.expect(0, "merge", project.mergeRequest());

        writeKotlinTest(source, "renamed");
        project.expect(0, "graph", project.graphRequest());
        project.policy.put("enforceAppendOnlyTestEdits", false);
        Map<String, Object> scoped = project.plan();
        assertEquals("SCOPED", scoped.get("decision"), project.output);
        assertEquals(Map.of(":test", List.of("p.AdderTest")), scoped.get("selectedTests"));
        assertEquals(Map.of(source, "there is no verifier for this language."), scoped.get("editedTests"));
        assertTrue(project.output.contains("WARNING: 1 existing test file changed."), project.output);
        assertTrue(project.output.contains("  " + source + ": "), project.output);

        project.policy.put("enforceAppendOnlyTestEdits", true);
        Map<String, Object> full = project.plan();
        assertEquals("FULL", full.get("decision"));
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(full));
    }

    /** Give the compiled fixture a Kotlin SourceFile attribute without requiring a Kotlin compiler. */
    private void writeKotlinTest(String source, String method) throws Exception {
        Path file = project.repo.write(source, "package p\n// test method " + method + "\n");
        Path compiled = project.root.resolve("build/classes/test/p/AdderTest.class");
        ClassNode test = new ClassNode();
        new ClassReader(Files.readAllBytes(compiled)).accept(test, 0);
        test.sourceFile = file.getFileName().toString();
        test.methods.stream().filter(m -> m.name.equals("one")).findFirst().orElseThrow().name = method;
        ClassWriter writer = new ClassWriter(0);
        test.accept(writer);
        Files.write(compiled, writer.toByteArray());
    }

    @Test
    void weakenedDeletedAndRenamedTestsEscalate() throws Exception {
        project.repo.write(ADDER_TEST, EngineProject.test("Adder", "one", ""));
        project.graph();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(project.plan()));
        assertTrue(project.output.startsWith("FULL: TEST_WEAKENED: The existing test source " + ADDER_TEST
                + " changed: "), project.output);
        project.policy.put("enforceAppendOnlyTestEdits", false);
        Map<String, Object> scoped = project.plan();
        assertEquals("SCOPED", scoped.get("decision"));
        assertEquals(Map.of(":test", List.of("p.AdderTest")), scoped.get("selectedTests"));
        assertEquals(Set.of(ADDER_TEST), ((Map<?, ?>) scoped.get("editedTests")).keySet());
        assertTrue(project.output.contains("WARNING: 1 existing test file changed."), project.output);
        assertTrue(project.output.contains("  " + ADDER_TEST + ": "), project.output);
        project.policy.put("enforceAppendOnlyTestEdits", true);

        project.repo.delete(ADDER_TEST);
        project.graph();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(project.plan()));
        project.repo.write("src/test/java/p/SumTest.java",
                EngineProject.test("Adder", "one", "new Adder().add(1, 2);").replace("class Adder", "class Sum"));
        project.graph();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(project.plan()));
    }

    /** The new class takes the place of the annotation that the import on demand would bring. */
    @Test
    void classOfThePackageThatHidesAnImportedAnnotationEscalates() throws Exception {
        String base = EngineProject.test("Adder", "one", "new Adder().add(1, 2);").replace("api.Test;", "api.*;");
        project.repo.write(ADDER_TEST, base);
        project.repo.commit();
        project.graph();
        project.expect(0, "merge", project.mergeRequest());
        project.repo.write(ADDER_TEST, base.replace("    @Test void one", "    @Disabled @Test void two() { }\n    @Test void one"));
        project.graph();
        assertEquals("SCOPED", project.plan().get("decision"));
        project.repo.write("src/test/java/p/Disabled.java", "package p;\n@interface Disabled { }\n");
        project.graph();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(project.plan()));
    }

    @Test
    void missingAndDamagedBaselinesEscalate() throws Exception {
        Path coverage = project.root.resolve(".test-gate/baseline/coverage.json");
        Path receipt = project.root.resolve(".test-gate/baseline/receipt.json");
        String goodCoverage = Files.readString(coverage);
        String goodReceipt = Files.readString(receipt);

        Files.writeString(coverage, goodCoverage.replace("p/Upper", "p/Other"));
        assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(project.plan()));
        Files.writeString(coverage, goodCoverage);
        Files.writeString(receipt, goodReceipt.replace("\"testClasses\": 2", "\"testClasses\": 3"));
        assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(project.plan()));
        Files.writeString(receipt, "{");
        assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(project.plan()));

        Files.delete(receipt);
        assertEquals(List.of("BASELINE_UNSEALED"), EngineProject.codes(project.plan()));
        Map<String, Object> request = project.planRequest();
        Map<String, Object> baseline = new TreeMap<>(CanonicalJson.object(request.get("baseline"), "baseline"));
        baseline.put("requireSealed", false);
        request.put("baseline", baseline);
        project.expect(0, "plan", request);
        assertTrue(project.output.startsWith("SCOPED"), project.output);

        Files.delete(coverage);
        assertEquals(List.of("BASELINE_MISSING"), EngineProject.codes(project.plan()));
        request.put("baseline", null);
        project.expect(0, "plan", request);
        assertEquals(List.of("BASELINE_MISSING"), EngineProject.codes(project.json("build/selection.json")).subList(0, 1));
        assertEquals(null, project.json("build/selection.json").get("baseCommit"));
    }

    @Test
    void sealKeyHasToMatch() throws Exception {
        project.environment.put(Seal.KEY_VARIABLE, "secret");
        assertEquals(List.of("BASELINE_UNSEALED"), EngineProject.codes(project.plan()));
        project.expect(0, "merge", project.mergeRequest());
        assertEquals(List.of(), EngineProject.codes(project.plan()));
        project.environment.clear();
        assertEquals(List.of("BASELINE_UNSEALED"), EngineProject.codes(project.plan()));
        project.environment.put(Seal.KEY_VARIABLE, "other");
        assertEquals(List.of("BASELINE_INVALID"), EngineProject.codes(project.plan()));
    }

    @Test
    void otherToolchainAndUnavailableCommitEscalate() throws Exception {
        project.toolchain.put("java", "25");
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("TOOLCHAIN_MISMATCH"), EngineProject.codes(selection));
        assertEquals("FULL", selection.get("naturalDecision"));
        project.toolchain.put("java", "21");

        project.repo.git("update-ref", "-d", "HEAD");
        project.repo.git("commit", "-q", "-m", "new history");
        project.repo.git("reflog", "expire", "--expire=now", "--all");
        project.repo.git("gc", "-q", "--prune=now");
        assertEquals(List.of("BASELINE_COMMIT_UNAVAILABLE"), EngineProject.codes(project.plan()));
    }

    @Test
    void otherDiscoveryAndOtherLibrariesEscalate() throws Exception {
        project.discovery.put("excludes", "[**/UpperTest.class]");
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"), EngineProject.codes(project.plan()));
        assertTrue(project.output.contains("excludes was [] and is [**/UpperTest.class]"), project.output);
        project.discovery.put("excludes", "[]");

        // As with a closure, which has no name to compare.
        project.excluded.add("p.UpperTest");
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"), EngineProject.codes(project.plan()));
        assertTrue(project.output.contains("p.UpperTest"), project.output);
        project.excluded.clear();
        project.excluded.add("p.Unknown");
        // A new helper that the patterns leave out.
        project.excluded.add("p.UpperTest$New");
        assertEquals("SCOPED", project.plan().get("decision"));

        project.classpath.set(1, "library.jar 3");
        assertEquals(List.of("TEST_CLASSPATH_CHANGED"), EngineProject.codes(project.plan()));
        assertTrue(project.output.contains("baseline: library.jar."), project.output);
        project.classpath.set(1, "junit.jar 1");
        project.classpath.set(0, "library.jar 2");
        assertEquals(List.of("TEST_CLASSPATH_CHANGED"), EngineProject.codes(project.plan()));
        assertTrue(project.output.contains("baseline: the order."), project.output);
    }

    @Test
    void filterOfTheRecordingProvesNothingWithoutIt() throws Exception {
        project.discovery.put("excludes", "[**/UpperTest.class]");
        project.excluded.add("p.UpperTest");
        Files.delete(project.root.resolve("build/results/TEST-p.UpperTest.xml"));
        project.shard("Adder");
        project.expect(0, "merge", project.mergeRequest());
        // Nobody can find it in the same way, so nobody has to run it.
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));

        project.discovery.put("excludes", "[]");
        project.excluded.clear();
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("TEST_DISCOVERY_CHANGED"), EngineProject.codes(selection));
        assertEquals(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")), selection.get("selectedTests"));
        project.clearResults();
        project.report("AdderTest", "one()");
        failsVerification("TEST_NOT_EXECUTED");
    }

    @Test
    void failedMergeKeepsTheOldBaseline() throws Exception {
        List<String> names = List.of("coverage.json", "graph.json", "receipt.json");
        List<String> before = new ArrayList<>();
        for (String name : names) {
            before.add(Files.readString(project.root.resolve(".test-gate/baseline/" + name)));
        }
        project.repo.write("build/recorded", "earlier recording\n");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains(":test did not run in this recording"), project.errors);

        project.repo.write("build/recorded", "recording\n");
        project.toolchain.put("java", "25");
        // A directory that is not empty cannot be replaced.
        Map<String, Object> request = project.mergeRequest();
        request.put("outputReceipt", project.path(".test-gate"));
        project.expect(3, "merge", request);
        for (String name : names) {
            assertEquals(before.removeFirst(),
                    Files.readString(project.root.resolve(".test-gate/baseline/" + name)));
        }
        try (Stream<Path> files = Files.list(project.root.resolve(".test-gate/baseline"))) {
            assertEquals(3, files.count());
        }
        project.expect(0, "merge", project.mergeRequest());
        assertEquals("SCOPED", project.plan().get("decision"));
    }

    @Test
    void shadowRunOfAChangeThatNeedsAFullRunHasItsLineToo() throws Exception {
        project.toolchain.put("java", "25");
        Map<String, Object> shadow = project.planRequest();
        shadow.put("mode", "shadow");
        project.expect(0, "plan", shadow);
        String line = "Shadow check: this change runs everything without shadow mode too, so nothing would have been "
                + "missed.";
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        assertTrue(project.output.strip().endsWith(line), project.output);
        project.report("UpperTest", "!one()");
        failsVerification("TEST_FAILED");
        assertEquals(line, project.output.strip());
    }

    @Test
    void missedFailureTripsTheKillSwitchUntilItIsCleared() throws Exception {
        changeAdder();
        Map<String, Object> shadow = project.planRequest();
        shadow.put("mode", "shadow");
        project.expect(0, "plan", shadow);
        assertTrue(project.output.contains("The selector alone would have chosen 1 of 2 test classes (50.0%)"),
                project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "!one()");
        failsVerification("MISSED_FAILURE");
        assertEquals("Shadow check: the selector alone would have run 1 of 2 test classes (50.0%). It would have MISSED "
                + "the 1 test class that failed.", project.output.strip());
        Map<String, Object> tripped = project.json(".test-gate/killswitch.json");
        assertEquals(Map.of(":test", List.of("p.UpperTest")), tripped.get("missedFailures"));

        Map<String, Object> selection = project.plan();
        assertEquals(List.of("KILLSWITCH_ACTIVE"), EngineProject.codes(selection));
        assertEquals("SCOPED", selection.get("naturalDecision"));

        Map<String, Object> clear = new TreeMap<>(Map.of("schemaVersion", 1, "reason", " ", "killSwitch",
                project.path(".test-gate/killswitch.json"), "auditLog",
                project.path(".test-gate/killswitch-audit.log")));
        project.expect(3, "clear-killswitch", clear);
        clear.put("reason", "Added the missing\nrule");
        project.expect(0, "clear-killswitch", clear);
        assertFalse(Files.exists(project.root.resolve(".test-gate/killswitch.json")));
        List<String> log = Files.readAllLines(project.root.resolve(".test-gate/killswitch-audit.log"));
        assertEquals(1, log.size());
        Map<String, Object> entry = CanonicalJson.parseObject(log.getFirst());
        assertEquals("Added the missing\nrule", entry.get("reason"));
        assertEquals("2030-01-02T03:04:05Z", entry.get("clearedAt"));
        assertEquals(tripped, CanonicalJson.parseObject((String) entry.get("killSwitch")));
        assertEquals("SCOPED", project.plan().get("decision"));

        project.repo.write(".test-gate/killswitch.json", "not json");
        assertEquals(List.of("KILLSWITCH_ACTIVE"), EngineProject.codes(project.plan()));
    }

    /** Upper can call Adder, and the recording shows that UpperTest did not get there. */
    private void recordUpperThatCanCallAdder() throws Exception {
        project.repo.write("src/main/java/p/Upper.java", "package p;\npublic class Upper { public String of(String s) { "
                + "return s.isEmpty() ? \"\" + new Adder().add(1, 2) : s.toUpperCase(); } }\n");
        project.recordUpperTest(EngineProject.test("Upper", "one", "new Upper().of(\"x\");"));
    }

    @Test
    void changedBodySelectsWhatRanItAndExplainSaysWhyTheOtherTestIsLeftOut() throws Exception {
        recordUpperThatCanCallAdder();
        Map<String, Object> request = project.with("headGraph", project.path("build/graph.json"));
        request.put("baseline", project.planRequest().get("baseline"));
        request.put("file", ADDER);
        request.put("test", "p.UpperTest");
        project.expect(0, "explain", request);
        assertEquals(List.of("class:p/Adder -> class:p/Upper -> test:p.UpperTest",
                "p.UpperTest did not run p.Adder in the recording and does not refer to it itself. So a change of method "
                        + "bodies alone does not select it by this path (with policy.bodyChanges = 'recorded')."),
                project.output.lines().toList());
        request.put("test", null);
        project.expect(0, "explain", request);
        assertEquals(List.of(ADDER + " can affect 2 test classes", "  class:p/Adder -> test:p.AdderTest",
                "  class:p/Adder -> class:p/Upper -> test:p.UpperTest",
                "A change of method bodies alone selects 1 of them (with policy.bodyChanges = 'recorded'):",
                "  p.AdderTest ran p.Adder in the recording."), project.output.lines().toList());

        changeAdder();
        Map<String, Object> selection = project.plan();
        assertEquals("recorded", selection.get("bodyChanges"));
        assertEquals(Map.of(":test", List.of("p.AdderTest")), selection.get("selectedTests"));
        assertEquals("It ran p.Adder in the recording, and p.Adder changed.", CanonicalJson.object(CanonicalJson.object(
                selection.get("testReasons"), "testReasons").get("p.AdderTest"), "reason").get("message"));

        project.policy.put("bodyChanges", "graph");
        selection = project.plan();
        assertEquals("graph", selection.get("bodyChanges"));
        assertEquals(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")), selection.get("selectedTests"));
    }

    /** A complete run finds what the rule for changed bodies missed, and then every run is a complete one. */
    @Test
    void failureThatTheRecordingDidNotPredictTripsTheKillSwitch() throws Exception {
        recordUpperThatCanCallAdder();
        changeAdder();
        Map<String, Object> shadow = project.planRequest();
        shadow.put("mode", "shadow");
        project.expect(0, "plan", shadow);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "!one()");
        failsVerification("MISSED_FAILURE");
        assertEquals(Map.of(":test", List.of("p.UpperTest")),
                project.json(".test-gate/killswitch.json").get("missedFailures"));
        assertEquals(Map.of(":test", List.of("p.AdderTest", "p.UpperTest")), project.plan().get("selectedTests"));
    }

    @Test
    void baselineNeedsACleanGreenRecording() throws Exception {
        project.report("AdderTest", "!one()");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("p.AdderTest of :test failed"), project.errors);
        project.report("AdderTest", "one()");
        project.repo.write("notes.txt", "x");
        project.expect(2, "merge", project.mergeRequest());
        project.graph();
        project.repo.delete("notes.txt");
        project.expect(2, "merge", project.mergeRequest());
        assertEquals(List.of(), EngineProject.codes(project.plan()));
    }

    @Test
    void gateFilesOfOtherProjectsAreNoChange() throws Exception {
        project.repo.write("lib/.test-gate/baseline/graph.json", "x");
        assertEquals("FULL", project.plan().get("decision"));
        project.otherGateFiles.add(project.path("lib/.test-gate/baseline/graph.json"));
        project.otherGateFiles.add(project.path("lib/.test-gate/killswitch.json"));
        assertEquals("SCOPED", project.plan().get("decision"));
        project.clearResults();
        project.repo.write("lib/.test-gate/killswitch.json", "{}");
        project.expect(0, "verify", project.verifyRequest());
        project.repo.write("lib/.test-gate/baseline/graph2.json", "x");
        assertEquals("FULL", project.plan().get("decision"));
    }

    @Test
    void onlyTheNamedGateFilesKeepTheTreeClean() throws Exception {
        project.report("AdderTest", "one()");
        project.repo.write(".test-gate/killswitch-audit.log", "x");
        project.graph();
        project.expect(0, "merge", project.mergeRequest());

        project.repo.write(".test-gate/baseline/coverage2.json", "x");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("with uncommitted changes"), project.errors);
        project.graph();
        project.repo.delete(".test-gate/baseline/coverage2.json");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("the graph is from a dirty working tree"), project.errors);

        // The usual names mean nothing if the request does not list them.
        project.graph();
        project.gateFiles.remove(project.path(".test-gate/killswitch-audit.log"));
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("with uncommitted changes"), project.errors);
    }

    @Test
    void classWithoutReportInTheRecordingIsNotExpected() throws Exception {
        Files.delete(project.root.resolve("build/results/TEST-p.UpperTest.xml"));
        project.shard("Adder");
        project.expect(0, "merge", project.mergeRequest());
        assertTrue(project.output.contains("p.UpperTest"), project.output);
        project.repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s + s; } }\n");
        project.graph();
        assertEquals(Map.of(":test", List.of()), project.plan().get("selectedTests"));
        project.repo.write("src/test/java/p/UpperTest.java", EngineProject.test("Upper", "one", "new Upper().of(\"x\");")
                .replaceFirst("}\n}", "}\n    @Test void two() { }\n}"));
        project.graph();
        assertEquals(Map.of(":test", List.of("p.UpperTest")), project.plan().get("selectedTests"));
        project.clearResults();
        failsVerification("TEST_NOT_EXECUTED");
    }

    @Test
    void recordedTestWithoutReportIsNoBaseline() throws Exception {
        project.repo.delete("build/results/TEST-p.AdderTest.xml");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("p.AdderTest"), project.errors);
        project.repo.write("build/results/TEST-p.AdderTest.xml", "<testsuite name='p.AdderTest'/>");
        project.expect(2, "merge", project.mergeRequest());
        assertTrue(project.errors.contains("p.AdderTest of :test is in a shard but has no result"), project.errors);
    }

    @Test
    void planRejectsAGraphOfOlderSources() throws Exception {
        project.repo.write(ADDER, EngineProject.adder("a / (b - b)"));
        project.expect(3, "plan", project.planRequest());
        assertTrue(project.errors.contains("sources"), project.errors);
        assertFalse(Files.exists(project.root.resolve("build/selection.json")));
        project.graph();
        assertEquals(Map.of(":test", List.of("p.AdderTest")), project.plan().get("selectedTests"));

        project.repo.write("src/main/resources/new.txt", "x");
        project.expect(3, "plan", project.planRequest());
        project.repo.delete("src/main/resources/new.txt");
        project.plan();
        project.repo.delete(ADDER_TEST);
        project.expect(3, "plan", project.planRequest());
    }

    @Test
    void fileNamedLikeTheKillSwitchIsNotExempt() throws Exception {
        String path = ".test-gate/killswitch-rules.json";
        project.policy.put("sourceReadingTests", Map.of("p.AdderTest", List.of(path)));
        project.repo.write(path, "{}");
        Map<String, Object> selection = project.plan();
        assertEquals(List.of("POLICY_PATH", "UNMAPPED_FILE"), EngineProject.codes(selection));
        // The plan has both reasons. For a person the rule says it all.
        assertTrue(project.output.startsWith("FULL: POLICY_PATH: " + path + " matches the rule "), project.output);
        assertEquals(1, project.output.lines().count(), project.output);
        assertEquals(Map.of(":test", List.of("p.AdderTest")), selection.get("wouldSelect"));
        assertEquals(List.of(path), CanonicalJson.array(selection.get("changedFiles"), "changedFiles").stream()
                .filter(file -> !file.toString().startsWith(".test-gate/baseline/")).toList());
    }

    @Test
    void untrackedFileThatCannotBeReadIsNamed() throws Exception {
        project.repo.write(".gitignore", "");
        project.repo.commit();
        failsToRead(".gradle/9.9.4/fileHashes/fileHashes.lock", " Add .gradle/ to .gitignore.");
        failsToRead("sub/build/tmp/x.bin", " Add sub/build/ to .gitignore.");
        failsToRead("cache/x.lock", " If a build writes it, add it to .gitignore.");
        failsToRead("src/main/resources/build/x.txt", "");
    }

    private void failsToRead(String path, String advice) throws Exception {
        Path file = project.repo.write(path, "x");
        if (System.getProperty("os.name").startsWith("Windows")) {
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                channel.lock();
                project.expect(3, "graph", project.graphRequest());
            }
        } else {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
            project.expect(3, "graph", project.graphRequest());
        }
        assertTrue(project.errors.contains("Cannot read " + file + " ("), project.errors);
        assertTrue(project.errors.strip().endsWith(")." + advice), project.errors);
        assertFalse(Files.exists(project.root.resolve("build/graph.json")));
        Files.delete(file);
    }

    @Test
    void backupOfTheKillSwitchIsNotExempt() throws Exception {
        project.repo.write(".test-gate/killswitch.json.bak", "{}");
        assertEquals(List.of("POLICY_PATH", "UNMAPPED_FILE"), EngineProject.codes(project.plan()));
    }

    @Test
    void fileNextToTheBaselineMakesTheRecordingDirty() throws Exception {
        project.repo.write(".test-gate/baseline/rules.json", "{}");
        project.expect(2, "merge", project.mergeRequest());
        project.repo.delete(".test-gate/baseline/rules.json");
        project.expect(0, "merge", project.mergeRequest());
    }

    /** Commits a test class with the given methods, records it, and breaks the production code. */
    private String recordThenBreak(String results, String... methods) throws Exception {
        StringBuilder more = new StringBuilder("}");
        for (int i = 1; i < methods.length; i++) {
            more.append("\n    @Test void ").append(methods[i]).append("() { }");
        }
        String source = EngineProject.test("Adder", methods[0], "new Adder().add(1, 2);")
                .replaceFirst("}\n}", more + "\n}");
        project.repo.write(ADDER_TEST, source);
        project.repo.commit();
        project.graph();
        project.repo.write("build/results/TEST-p.AdderTest.xml", results);
        project.expect(0, "merge", project.mergeRequest());
        project.repo.write(ADDER, EngineProject.adder("a / (b - b)"));
        project.graph();
        return source;
    }

    @Test
    void testsWhoseNamesDifferOnlyInANumberAreDifferentTests() throws Exception {
        String results = "<testsuite name='p.AdderTest'><testcase name='case1()'/></testsuite>";
        String source = recordThenBreak(results, "case1");
        project.repo.write(ADDER_TEST, source.replaceFirst("}\n}", "}\n    @Test void case2() { }\n}"));
        project.graph();
        assertEquals("SCOPED", project.plan().get("decision"));
        project.clearResults();
        project.report("AdderTest", "case2()");
        failsVerification("FEWER_TESTS");
    }

    private void reportSkipped(String test, String method) throws Exception {
        project.repo.write("build/results/TEST-p." + test + ".xml", "<testsuite name='p." + test + "'><testcase name='"
                + method + "' classname='p." + test + "'><skipped/></testcase></testsuite>");
    }

    /**
     * The baseline has the results under the old name of the task. A test that it knows must not get lost on the way:
     * neither by a skip nor by running less.
     */
    @Test
    void resultsOfARenamedTaskAreComparedWithTheBaseline() throws Exception {
        project.task = ":unitTest";
        project.graph();
        assertEquals(List.of("NEW_TEST_TASK", "TEST_TASK_MISSING"), EngineProject.codes(project.plan()), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());

        project.plan();
        project.clearResults();
        project.report("UpperTest", "one()");
        reportSkipped("AdderTest", "one()");
        failsVerification("NEW_SKIP");

        project.plan();
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "other()");
        failsVerification("FEWER_TESTS");
    }

    @Test
    void aNamedRemovalAndANewSkipBothHaveNotices() throws Exception {
        project.repo.write("src/test/java/p/LaterTest.java", EngineProject.test("Later", "soon", "")
                .replace("@Test", "@org.junit.jupiter.api.Disabled @Test"));
        project.graph();
        assertEquals(Map.of(":test", List.of("p.LaterTest")), project.plan().get("selectedTests"));
        project.clearResults();
        reportSkipped("LaterTest", "soon()");
        project.expect(0, "verify", project.verifyRequest());
        assertTrue(project.output.contains("Note: p.LaterTest skipped 'soon()' 1 times in :test. The baseline does not "
                + "know this test. Check that it is meant to be skipped."),
                project.output);
        assertEquals("PASSED", project.json("build/receipt.json").get("outcome"));

        project.repo.write(ADDER_TEST, EngineProject.test("Adder", "renamed", "new Adder().add(1, 2);")
                .replace("@Test", "@org.junit.jupiter.api.Disabled @Test"));
        project.graph();
        assertEquals(List.of("TEST_WEAKENED"), EngineProject.codes(project.plan()));
        project.clearResults();
        reportSkipped("LaterTest", "soon()");
        reportSkipped("AdderTest", "renamed()");
        project.report("UpperTest", "one()");
        project.expect(0, "verify", project.verifyRequest());
        assertTrue(project.output.contains("removed 'one()' of p.AdderTest"), project.output);
        assertTrue(project.output.contains("p.AdderTest skipped 'renamed()'"), project.output);
    }

    @Test
    void skipCannotMoveToAnotherMethod() throws Exception {
        String results = "<testsuite name='p.AdderTest'><testcase name='one()'>%s</testcase>"
                + "<testcase name='two()'>%s</testcase></testsuite>";
        recordThenBreak(results.formatted("", "<skipped/>"), "one", "two");
        project.plan();
        project.clearResults();
        project.repo.write("build/results/TEST-p.AdderTest.xml", results.formatted("<skipped/>", ""));
        failsVerification("NEW_SKIP");
        project.repo.write("build/results/TEST-p.AdderTest.xml", results.formatted("", "<skipped/>"));
        project.expect(0, "verify", project.verifyRequest());
    }

    @Test
    void skipCannotMoveBetweenNestedClassesWithEqualMethodNames() throws Exception {
        skipMoves("""
                package p;
                import org.junit.jupiter.api.*;
                class AdderTest {
                    @Nested class Debit { @Test void check() { new Adder().add(1, 2); } }
                    @Nested class Credit { @Test void check() { } }
                }
                """, "classname='p.AdderTest$Debit' name='check()'", "classname='p.AdderTest$Credit' name='check()'");
    }

    @Test
    void skipCannotMoveBetweenLabelsThatDifferInANumber() throws Exception {
        skipMoves("""
                package p;
                import org.junit.jupiter.api.*;
                class AdderTest {
                    @DisplayName("order [item#12]") @Test void first() { new Adder().add(1, 2); }
                    @DisplayName("order [item#13]") @Test void second() { }
                }
                """, "classname='p.AdderTest' name='order [item#12]'", "classname='p.AdderTest' name='order [item#13]'");
    }

    private void skipMoves(String source, String first, String second) throws Exception {
        String results = "<testsuite name='p.AdderTest'><testcase " + first + ">%s</testcase><testcase " + second
                + ">%s</testcase></testsuite>";
        project.repo.write(ADDER_TEST, source);
        project.repo.commit();
        project.graph();
        project.repo.write("build/results/TEST-p.AdderTest.xml", results.formatted("", "<skipped/>"));
        project.expect(0, "merge", project.mergeRequest());
        project.repo.write(ADDER, EngineProject.adder("a / (b - b)"));
        project.graph();
        assertEquals(Map.of(":test", List.of("p.AdderTest")), project.plan().get("selectedTests"));
        project.clearResults();
        project.repo.write("build/results/TEST-p.AdderTest.xml", results.formatted("<skipped/>", ""));
        failsVerification("NEW_SKIP");
    }

    @Test
    void testWithUnknownSourceIsVerified() throws Exception {
        Map<String, Object> layout = new TreeMap<>(
                CanonicalJson.object(project.graphRequest().get("project"), "project"));
        // Without the directory, the test class has no source file.
        layout.put("testSourceDirs", List.of());
        // The baseline says which files the source directories had, so it is recorded without the directory too.
        project.expect(0, "graph", in(layout, project.graphRequest()));
        project.expect(0, "merge", in(layout, project.mergeRequest()));

        project.repo.write(ADDER, EngineProject.adder("b + a"));
        project.graph();
        project.expect(0, "graph", in(layout, project.graphRequest()));
        project.expect(0, "plan", in(layout, project.planRequest()));
        assertEquals(Map.of(":test", List.of("p.AdderTest")),
                project.json("build/selection.json").get("selectedTests"), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.expect(0, "verify", in(layout, project.verifyRequest()));
        project.report("AdderTest", "other()");
        project.expect(2, "verify", in(layout, project.verifyRequest()));
        assertTrue(project.errors.contains("FEWER_TESTS: "), project.errors);

        // The same run with other source directories is not the run that was planned.
        project.expect(2, "verify", project.verifyRequest());
        assertTrue(project.errors.startsWith("WORKING_TREE_CHANGED: The files of the source directories are not the "
                + "ones that the tests were selected with."), project.errors);
        assertTrue(project.errors.contains("or the source directories are other ones."), project.errors);
    }

    private static Map<String, Object> in(Map<String, Object> layout, Map<String, Object> request) {
        request.put("project", layout);
        return request;
    }

    @Test
    void foreignMarkerOtherTestAndLaterEditFailInTurn() throws Exception {
        changeAdder();
        assertEquals("SCOPED", project.plan().get("decision"));
        project.clearResults();
        project.report("AdderTest", "one()");
        project.repo.write("build/marker", "other");
        failsVerification("STALE_EXECUTION");
        project.clearResults();
        project.report("AdderTest", "other()");
        failsVerification("FEWER_TESTS");
        project.repo.write(ADDER, EngineProject.adder("a / (b - b)"));
        failsVerification("WORKING_TREE_CHANGED");
    }

    @Test
    void explainShowsPaths() throws Exception {
        Map<String, Object> request = project.with("headGraph", project.path("build/graph.json"));
        request.put("baseline", project.planRequest().get("baseline"));
        request.put("file", ADDER);
        request.put("test", "p.AdderTest");
        project.expect(0, "explain", request);
        assertEquals("class:p/Adder -> test:p.AdderTest", project.output.strip());
        request.put("test", "p.UpperTest");
        project.expect(0, "explain", request);
        assertTrue(project.output.startsWith("No path"), project.output);
        request.put("test", null);
        project.expect(0, "explain", request);
        assertEquals(ADDER + " can affect 1 test class", project.output.lines().findFirst().orElseThrow());
        request.put("test", "p.AdderTest");
        request.put("file", null);
        project.expect(0, "explain", request);
        assertTrue(project.output.contains("  " + ADDER), project.output);
        assertFalse(project.output.contains("Upper"), project.output);
        request.put("test", null);
        project.expect(3, "explain", request);
    }

    @Test
    void requestsAreStrictAndOldResultsDoNotSurvive() throws Exception {
        assertEquals(3, project.run());
        assertEquals(3, project.run("plan"));
        assertEquals(3, project.run("unknown", "--request", "x"));
        assertEquals(3, project.run("plan", "--request", project.path("none.json")));

        Path selection = project.root.resolve("build/selection.json");
        for (Map.Entry<String, Object> change : Map.of("unknown", (Object) 1, "schemaVersion", 2, "mode", "fast",
                "toolchain", List.of(), "project", "none", "policy", Map.of()).entrySet()) {
            project.plan();
            Map<String, Object> request = project.planRequest();
            request.put(change.getKey(), change.getValue());
            project.expect(3, "plan", request);
            assertFalse(Files.exists(selection), "plan of an earlier run after a wrong " + change.getKey());
        }
        Map<String, Object> relative = project.planRequest();
        relative.put("output", "relative.json");
        project.expect(3, "plan", relative);
        for (String member : project.planRequest().keySet()) {
            if (member.equals("output")) {
                continue;
            }
            project.plan();
            Map<String, Object> incomplete = project.planRequest();
            incomplete.remove(member);
            project.expect(3, "plan", incomplete);
            assertTrue(project.errors.contains(member), project.errors);
            assertFalse(Files.exists(selection), "plan of an earlier run after a request without " + member);
        }

        project.plan();
        project.clearResults();

        project.plan();
        project.clearResults();
        project.expect(0, "verify", project.verifyRequest());
        Path receipt = project.root.resolve("build/receipt.json");
        assertEquals("PASSED", project.json("build/receipt.json").get("outcome"));
        Map<String, Object> wrongVerify = project.verifyRequest();
        wrongVerify.remove("tripOnMissedFailure");
        project.expect(3, "verify", wrongVerify);
        assertFalse(Files.exists(receipt), "receipt of an earlier run after a wrong request");

        project.expect(0, "verify", project.verifyRequest());
        Files.writeString(selection, Files.readString(selection).replace("\"SCOPED\"", "\"FULL\""));
        project.expect(3, "verify", project.verifyRequest());
        assertFalse(Files.exists(receipt));

        Path graph = project.root.resolve("build/graph.json");
        assertTrue(Files.exists(graph));
        Map<String, Object> wrongGraph = project.graphRequest();
        wrongGraph.remove("gateFiles");
        project.expect(3, "graph", wrongGraph);
        assertFalse(Files.exists(graph), "graph of an earlier run after a wrong request");
    }

    /**
     * The early deletion is for the result of an earlier run of the gate: a file at an absolute path. A request with
     * a mistake must not delete anything else.
     */
    @Test
    void earlyDeletionTakesOnlyAnOutputOfTheGate() throws Exception {
        Path directory = Files.createDirectory(project.root.resolve("build/empty"));
        Path relative = Files.createTempFile(Path.of("build"), "not-an-output", ".json");
        try {
            for (Path output : List.of(directory, relative)) {
                Map<String, Object> request = project.planRequest();
                request.remove("mode");
                request.put("output", output.toString());
                project.expect(3, "plan", request);
                assertTrue(Files.exists(output), output + " is no output of an earlier run");
            }
        } finally {
            Files.delete(relative);
        }

        // An output that is also an input: the command would read what it has just deleted, or overwrite its input.
        project.plan();
        for (String input : List.of("build/graph.json", ".test-gate/baseline/coverage.json",
                ".test-gate/killswitch-audit.log")) {
            project.repo.write(".test-gate/killswitch-audit.log", "kept\n");
            Map<String, Object> request = project.planRequest();
            request.put("output", project.path(input));
            project.expect(3, "plan", request);
            assertTrue(project.errors.contains("'output'") && project.errors.contains("also"), project.errors);
            assertTrue(Files.exists(project.root.resolve(input)), input + " is an input of the request");
            assertTrue(Files.exists(project.root.resolve("build/selection.json")));
        }
        project.clearResults();
        Map<String, Object> verify = project.verifyRequest();
        verify.put("output", project.path("build/selection.json"));
        project.expect(3, "verify", verify);
        assertTrue(Files.exists(project.root.resolve("build/selection.json")));
    }

    /** The baseline is the exception: a wrong request must not take away what earlier runs recorded. */
    @Test
    void wrongMergeRequestKeepsTheBaseline() throws Exception {
        String receipt = Files.readString(project.root.resolve(".test-gate/baseline/receipt.json"));
        Map<String, Object> request = project.mergeRequest();
        request.remove("recordingId");
        project.expect(3, "merge", request);
        assertEquals(receipt, Files.readString(project.root.resolve(".test-gate/baseline/receipt.json")));
        assertEquals("SCOPED", project.plan().get("decision"));
    }

    /**
     * The old plan cannot be removed. The command fails and names the file, and writes nothing next to it. Every
     * system refuses to delete a directory with content; Windows also refuses a file that another process holds open.
     */
    @Test
    void planThatCannotReplaceTheOldOneFailsAndNamesTheFile() throws Exception {
        Path selection = project.root.resolve("build/selection.json");
        Files.createDirectory(selection);
        Files.writeString(selection.resolve("kept.txt"), "x");
        project.expect(3, "plan", project.planRequest());
        assertTrue(project.errors.startsWith("plan failed: ") && project.errors.contains(selection.toString()),
                project.errors);
        assertEquals(1, project.errors.lines().count(), project.errors);
        assertEquals(List.of("kept.txt"), names(selection));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void fileThatAnotherProgramHoldsOpenIsNamedAndKept() throws Exception {
        project.plan();
        Path selection = project.root.resolve("build/selection.json");
        String old = Files.readString(selection);
        List<String> before = names(selection.getParent());
        try (FileChannel held = FileChannel.open(selection, StandardOpenOption.READ,
                ExtendedOpenOption.NOSHARE_DELETE)) {
            project.expect(3, "plan", project.planRequest());
            assertTrue(project.errors.startsWith("plan failed: ") && project.errors.contains(selection.toString()),
                    project.errors);
            assertEquals(1, project.errors.lines().count(), project.errors);
            assertTrue(held.isOpen());
        }
        assertEquals(old, Files.readString(selection));
        assertEquals(before, names(selection.getParent()), "no temporary file is left");

        // The same for a source file: the plan cannot know its content, so it fails and leaves no selection.
        try (FileChannel held = FileChannel.open(project.root.resolve(ADDER), StandardOpenOption.WRITE);
                FileLock lock = held.lock()) {
            project.repo.write("README.md", "# Changed\n");
            project.expect(3, "plan", project.planRequest());
            assertTrue(lock.isValid());
            assertTrue(project.errors.contains("Adder.java"), project.errors);
            assertEquals(1, project.errors.lines().count(), project.errors);
        }
        assertFalse(Files.exists(selection));
    }

    private static List<String> names(Path directory) throws Exception {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void forcedRunIsFull() throws Exception {
        Map<String, Object> request = project.planRequest();
        request.put("forceFull", true);
        project.expect(0, "plan", request);
        assertEquals(List.of("FORCED"), EngineProject.codes(project.json("build/selection.json")));
        assertTrue(project.output.startsWith("FULL: FORCED: A full run was requested."), project.output);
    }

    @Test
    void preflightDiffersFromAuthoritativeOnlyInItsName() throws Exception {
        changeAdder();
        project.repo.write("notes.txt", "x\n");
        List<Map<String, Object>> receipts = new ArrayList<>();
        List<Map<String, Object>> plans = new ArrayList<>();
        for (String mode : List.of("preflight", "authoritative")) {
            Map<String, Object> request = project.planRequest();
            request.put("mode", mode);
            project.expect(0, "plan", request);
            String summary = project.output;
            plans.add(project.json("build/selection.json"));
            project.clearResults();
            project.report("AdderTest", "one()");
            project.report("UpperTest", "one()");
            project.expect(0, "verify", project.verifyRequest());
            receipts.add(project.json("build/receipt.json"));
            assertTrue(summary.startsWith("FULL: UNMAPPED_FILE: "), summary);
        }
        for (List<Map<String, Object>> pair : List.of(plans, receipts)) {
            assertEquals("preflight", pair.get(0).get("mode"));
            assertEquals("authoritative", pair.get(1).get("mode"));
            for (Map<String, Object> document : pair) {
                document.keySet().removeAll(List.of("mode", "planId", "selectionSha256", "seal"));
            }
            assertEquals(pair.get(0), pair.get(1));
        }
    }

    @Test
    void fullRunListsTheCodeOfEveryReason() throws Exception {
        project.repo.write("notes.txt", "x\n");
        Map<String, Object> request = project.planRequest();
        request.put("forceFull", true);
        project.expect(0, "plan", request);
        List<String> lines = project.output.lines().toList();
        assertTrue(lines.get(0).startsWith("FULL: UNMAPPED_FILE: "), project.output);
        assertEquals("  also: FORCED: A full run was requested.", lines.get(1));
        assertEquals(2, lines.size(), project.output);
    }

    /** Stdout is read by line as well: a value of the build with a line break must not start a new message. */
    @Test
    void summaryWithALineBreakInAValueStaysOneLine() throws Exception {
        project.discovery.put("junit.jupiter.displayname.generator.default", "first\r\nsecond\tthird");
        project.plan();
        assertEquals(List.of("FULL: TEST_DISCOVERY_CHANGED: :test finds its tests in another way than in the baseline: "
                + "junit.jupiter.displayname.generator.default was null and is first\\r\\nsecond\\tthird."),
                project.output.lines().toList());

        Map<String, Object> request = project.with("headGraph", project.path("build/graph.json"));
        request.put("baseline", project.planRequest().get("baseline"));
        request.put("file", "docs/a\nb.md");
        request.put("test", "p.UpperTest");
        project.expect(0, "explain", request);
        assertEquals(List.of("No path from docs/a\\nb.md to p.UpperTest"), project.output.lines().toList());
    }

    @Test
    void configurationMistakeNamesTheOptionAndHasItsOwnExitCode() throws Exception {
        project.plan();
        Map<String, Object> mistakes = new TreeMap<>();
        mistakes.put("canaries", List.of("p.None"));
        mistakes.put("sourceReadingTests", Map.of("p.None", List.of("docs/**")));
        mistakes.put("ignored", List.of("docs/[a-z].md"));
        mistakes.put("alwaysFullRun", List.of("/absolute/**"));
        mistakes.put("disabledRules", List.of("core.typo"));
        mistakes.put("bodyChanges", "static");
        for (var mistake : mistakes.entrySet()) {
            Object valid = project.policy.put(mistake.getKey(), mistake.getValue());
            project.expect(4, "plan", project.planRequest());
            assertTrue(project.errors.startsWith("Configuration error (policy." + mistake.getKey() + "): "),
                    project.errors);
            assertEquals(1, project.errors.lines().count(), project.errors);
            assertFalse(Files.exists(project.root.resolve("build/selection.json")));
            project.policy.put(mistake.getKey(), valid);
        }
        project.policy.put("sourceReadingTests", Map.of("p.AdderTest", List.of("docs/{a,b}")));
        project.expect(4, "plan", project.planRequest());
        assertEquals("Configuration error (policy.sourceReadingTests): Glob 'docs/{a,b}' uses '{': only * and ** are "
                + "supported", project.errors.strip());
    }

    /** Whoever reads the errors takes one line for one message, also if a value of the user has a line break. */
    @Test
    void messageWithALineBreakInAValueStaysOneLine() throws Exception {
        project.policy.put("ignored", List.of("src/\r\n[abc]\tx"));
        project.expect(4, "plan", project.planRequest());
        assertEquals(1, project.errors.lines().count(), project.errors);
        assertTrue(project.errors.startsWith("Configuration error (policy.ignored): Glob 'src/\\r\\n[abc]\\tx' "),
                project.errors);

        assertEquals("a\\nb\\u001b[31m\\u2028c d", Main.oneLine("a\nb\u001b[31m\u2028c d"));
        assertEquals(3, project.run("plan", "--request", "none\nsuch.json"));
        assertEquals(1, project.errors.lines().count(), project.errors);
    }

    @Test
    void repositoryWithoutACommitIsExplained() throws Exception {
        EngineProject empty = new EngineProject(temp.resolve("empty"));
        empty.repo.write("src/main/java/p/Adder.java", EngineProject.adder("a + b"));
        empty.expect(4, "graph", empty.graphRequest());
        assertTrue(empty.errors.startsWith("Configuration error (repository): "), empty.errors);
        assertTrue(empty.errors.contains("has no commit"), empty.errors);
        assertFalse(empty.errors.contains("rev-parse"), empty.errors);
    }

    /** A wrong path of the project is a mistake of the configuration, with its exit code and one line. */
    @Test
    void bareRepositoryAndGitDirectoryAreExplained() throws Exception {
        Path bare = temp.toRealPath().resolve("bare.git");
        project.repo.git("clone", "-q", "--bare", project.root.toUri().toString(), bare.toString());
        for (Path directory : List.of(bare, project.root.resolve(".git"))) {
            for (String command : List.of("graph", "plan")) {
                Map<String, Object> request = command.equals("graph") ? project.graphRequest() : project.planRequest();
                Map<String, Object> layout = new TreeMap<>(CanonicalJson.object(request.get("project"), "project"));
                layout.put("repoRoot", directory.toString());
                layout.put("projectDir", directory.toString());
                request.put("project", layout);
                project.expect(4, command, request);
                assertTrue(project.errors.startsWith("Configuration error (repository): " + directory
                        + " is not in a Git working tree."), project.errors);
                assertEquals(1, project.errors.lines().count(), project.errors);
            }
        }
    }
}
