package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.proof.CompleteRuns.Run;
import com.triumphinteractive.testgate.proof.ProveMutations.Outcome;
import com.triumphinteractive.testgate.proof.ProveMutations.Result;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An archived run may stand in for a live one only if nothing that can change its result differs. */
class CompleteRunsTest {

    private static final String ONE = ":test p.OneTest";
    private static final String TWO = ":test p.TwoTest";
    private static final Set<String> TASKS = Set.of(":test");
    private static final Map<String, Object> INVENTORY = Map.of(":test", Map.of("p.OneTest", 1, "p.TwoTest", 1));
    private static final Mutant MUTANT = mutant("m", "wrong");
    private static final Run RED = run(1, ONE);

    @TempDir
    Path directory;
    private Path root;
    private Path template;
    private Map<String, String> environment;
    /** How often all tests ran. */
    private int runs;

    @BeforeEach
    void fixture() throws IOException {
        root = Files.createDirectories(directory.resolve("checkout"));
        template = Files.createDirectories(root.resolve("template"));
        environment = Workspace.environment(variables()::get);
        write("jdk/release", "JAVA_VERSION=\"21.0.11\"\n");
        write("checkout/gradle/wrapper/gradle-wrapper.properties", "distributionUrl=gradle-9.9.4-bin.zip\n");
        write("checkout/template/src/main/java/A.java", "class A { int right; }\n");
        write("checkout/template/build.gradle", "id 'gate' version '0.1'\nurl = '" + root.toUri() + "repo'\n");
        write("checkout/template/gradle.properties", "junitVersion=6.0.3\norg.gradle.jvmargs=-Xmx1g\n");
    }

    /** What the archive looks at in the session that starts a proof. */
    private Map<String, String> variables() {
        return new TreeMap<>(Map.of("JAVA_HOME", directory.resolve("jdk").toString(),
                "GRADLE_USER_HOME", directory.resolve("user").toString(), "SystemRoot", "C:\\Windows"));
    }

    @Test
    void sameInputsFindTheRun() throws IOException {
        archive().store(MUTANT, TASKS, RED);
        Run found = archive().find(MUTANT, TASKS);
        assertTrue(RED.sameAs(found));
        assertEquals("c0", found.commit());

        assertNull(archive().find(mutant("m", "other"), TASKS), "another edit");
        assertNull(archive().find(MUTANT, Set.of(":test", ":integrationTest")), "other tasks");
        // The id is only a name.
        assertNotNull(archive().find(mutant("renamed", "wrong"), TASKS));
    }

    @Test
    void everyInfluenceCounts() throws IOException {
        archive().store(MUTANT, TASKS, RED);
        differs("checkout/template/src/main/java/A.java", "class A { int righT; }\n");
        differs("checkout/template/gradle.properties", "junitVersion=6.1.3\norg.gradle.jvmargs=-Xmx1g\n");
        differs("checkout/template/src/main/resources/new.txt", "");
        differs("checkout/gradle/wrapper/gradle-wrapper.properties", "distributionUrl=gradle-9.9.5-bin.zip\n");
        differs("jdk/release", "JAVA_VERSION=\"21.0.12\"\n");
        differs("user/gradle.properties", "org.gradle.caching=false\n");
        differs("user/init.d/company.gradle", "println 'hello'\n");
        environment.put("SERVER_PORT", "1");
        assertNull(archive().find(MUTANT, TASKS), "another environment");
    }

    /** Two proofs never have the same crash file. Every other option changes the builds. */
    @Test
    void ofTheOptionsForTheDaemonsOnlyTheCrashFileDoesNotCount() throws IOException {
        archive().store(MUTANT, TASKS, RED);
        String properties = "junitVersion=6.0.3\norg.gradle.jvmargs=-Xmx1g";
        differs("checkout/template/gradle.properties", properties + " -Dspring.profiles.active=x\n");
        differs("checkout/template/gradle.properties", properties + " -XX:ErrorFile=C:/a/hs.log -Xmx256m\n");
        write("checkout/template/gradle.properties", properties + " -XX:ErrorFile=C:/a/hs.log\n");
        assertNotNull(archive().find(MUTANT, TASKS));
    }

    @Test
    void completeRunsHaveTheSameEnvironmentInEverySession() {
        Map<String, String> session = variables();
        session.putAll(Map.of("PATH", "/tools", "TEMP", "/session", "SERVER_PORT", "1", "JAVA_TOOL_OPTIONS", "-Dx=y",
                "TESTGATE_DAEMON_OPTIONS", "-Xmx256m", "GRADLE_OPTS", "-Dx=y", "GITHUB_STEP_SUMMARY", "/job.md"));
        assertEquals(environment, Workspace.environment(session::get));
        for (String name : List.of("SERVER_PORT", "JAVA_TOOL_OPTIONS", "TESTGATE_DAEMON_OPTIONS", "GRADLE_OPTS",
                "GITHUB_STEP_SUMMARY")) {
            assertFalse(environment.containsKey(name), name);
        }
        if (System.getProperty("os.name").startsWith("Windows")) {
            assertTrue(environment.keySet().containsAll(List.of("SystemRoot", "SystemDrive", "ComSpec", "PATH",
                    "PATHEXT", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP")), environment.toString());
        }
        session.remove("JAVA_HOME");
        assertThrows(NullPointerException.class, () -> Workspace.environment(session::get));
    }

    /** The same text can mean another library tomorrow. */
    @Test
    void versionsThatMoveAreRefused() throws IOException {
        for (String version : List.of("6.1.0-SNAPSHOT", "6.+", "+", "latest.release",
                "[6.0,7.0)", "[6.0, )", "(,7.0]")) {
            write("checkout/template/gradle.properties", "junitVersion=" + version + "\n");
            assertThrows(IllegalStateException.class, this::archive, version);
            write("checkout/template/gradle.properties", "junitVersion=6.0.3\n");
            write("checkout/template/build.gradle", "implementation 'a:b:" + version + "'\n");
            assertThrows(IllegalStateException.class, this::archive, version);
            write("checkout/template/build.gradle", "id 'gate' version '0.1'\n");
        }
        archive();
        // Ours is a snapshot most of the time, and it has no part in the run.
        write("checkout/template/build.gradle", "id 'gate' version '0.2-SNAPSHOT'\n");
        assertThrows(IllegalStateException.class, this::archive);
        Influences.of(root, template, "0.2-SNAPSHOT", environment);
    }

    /** Neither has a part in a run without the gate. The live controls would show it if that changed. */
    @Test
    void placeAndVersionOfTheGateDoNotCount() throws IOException {
        archive().store(MUTANT, TASKS, RED);
        write("checkout/template/build/output.txt", "x");
        write("checkout/template/.test-gate/baseline/graph.json", "{}");
        write("checkout/template/build.gradle", "id 'gate' version '0.2'\nurl = '" + root.toUri() + "repo'\n");
        assertNotNull(new CompleteRuns(directory.resolve("archive"),
                Influences.of(root, template, "0.2", environment)).find(MUTANT, TASKS));

        Path moved = directory.resolve("moved");
        Files.move(root, moved);
        root = moved;
        template = moved.resolve("template");
        write("moved/template/build.gradle", "id 'gate' version '0.1'\nurl = '" + root.toUri() + "repo'\n");
        assertNotNull(archive().find(MUTANT, TASKS));
    }

    @Test
    void withoutJava21NothingIsArchived() throws IOException {
        write("jdk/release", "JAVA_VERSION=\"25.0.1\"\n");
        assertThrows(IllegalStateException.class, this::archive);
        Files.delete(directory.resolve("jdk/release"));
        assertThrows(IllegalStateException.class, this::archive);
    }

    @Test
    void damagedOrPartialEntryIsNotUsed() throws IOException {
        archive().store(MUTANT, TASKS, RED);
        Path entry = entry();
        String text = Files.readString(entry);

        Files.writeString(entry, text.replace("p.OneTest", "p.SomeTest"));
        assertNull(archive().find(MUTANT, TASKS), "changed");
        Files.writeString(entry, text.substring(0, text.length() / 2));
        assertNull(archive().find(MUTANT, TASKS), "half a file");
        Files.writeString(entry, "");
        assertNull(archive().find(MUTANT, TASKS), "empty");

        // Well formed, with the right digest, and still not a run.
        for (String member : List.of("tests", "failedTests", "exitCode", "commit", "inputs")) {
            Map<String, Object> content = content(text);
            content.remove(member);
            CompleteRuns.write(entry, content);
            assertNull(archive().find(MUTANT, TASKS), "without " + member);
        }
        Map<String, Object> content = content(text);
        content.put("exitCode", 0);
        CompleteRuns.write(entry, content);
        assertNull(archive().find(MUTANT, TASKS), "red tests and a green build");
        content.put("exitCode", 1L + Integer.MAX_VALUE);
        CompleteRuns.write(entry, content);
        assertNull(archive().find(MUTANT, TASKS), "no exit code");

        // The next live run replaces it.
        assertEquals(Outcome.PASSED, check(archive(), false, RED, Set.of(ONE)).outcome());
        assertTrue(RED.sameAs(archive().find(MUTANT, TASKS)));
    }

    @Test
    void archivedRunIsComparedWithThePlanOfThisVersion() throws Exception {
        CompleteRuns archive = archive();
        Result first = check(archive, false, RED, Set.of(ONE));
        assertEquals(Outcome.PASSED, first.outcome());
        assertNull(first.data().get("reusedFrom"));
        assertEquals(1, runs);

        Result second = check(archive, false, RED, Set.of(ONE));
        assertEquals(Outcome.PASSED, second.outcome());
        assertEquals("c0", second.data().get("reusedFrom"));
        assertEquals(Set.of(ONE), second.data().get("fullRunFailedTests"));
        assertEquals(1, runs, "nothing ran");

        // This version selects less. A live run says so, too.
        Result escaped = check(archive, false, RED, Set.of(TWO));
        assertEquals(Outcome.ESCAPED, escaped.outcome());
        assertNull(escaped.data().get("reusedFrom"));
        assertEquals(2, runs);

        // It ran live to settle a doubt, and not as a control. The two must agree all the same.
        assertFalse(escaped.data().containsKey("control"));
        Result differs = check(archive, false, run(1, TWO), Set.of(TWO));
        assertEquals(Outcome.FAILED, differs.outcome());
        assertFalse(differs.data().containsKey("control"));
    }

    @Test
    void controlRunsLiveAndMustAgree() throws Exception {
        CompleteRuns archive = archive();
        archive.store(MUTANT, TASKS, RED);
        Result same = check(archive, true, RED, Set.of(ONE));
        assertEquals(Outcome.PASSED, same.outcome());
        assertEquals(true, same.data().get("control"));
        assertEquals(1, runs);

        // Each would pass by itself.
        for (Run other : List.of(run(0), run(1, TWO), run(1, ONE, TWO))) {
            Result differs = check(archive, true, other, Set.of(ONE, TWO));
            assertEquals(Outcome.FAILED, differs.outcome());
            assertEquals(false, differs.data().get("control"));
            assertTrue(differs.problem().contains("no reused run of this proof counts"), differs.problem());
            assertTrue(differs.problem().contains("exit code " + other.exit()), differs.problem());
        }
        assertTrue(RED.sameAs(archive.find(MUTANT, TASKS)), "the entry stays as evidence");
    }

    @Test
    void onlyACompleteRunIsStored() throws Exception {
        CompleteRuns archive = archive();
        check(archive, false, new Run(new TreeSet<>(Set.of(ONE)), new TreeSet<>(Set.of(ONE)), 1, "c0"), Set.of(ONE));
        assertNull(archive.find(MUTANT, TASKS), "a class has no report");
        check(archive, false, run(1), Set.of(ONE));
        assertNull(archive.find(MUTANT, TASKS), "failed for something else than a test");
    }

    /** Only the class of a deleted file can be missing. An edited one still has to report. */
    @Test
    void aTestThatTheMutantDeletesNeedsNoReport() throws Exception {
        Run withoutTwo = new Run(new TreeSet<>(Set.of(ONE)), new TreeSet<>(Set.of(ONE)), 1, "c0");
        Files.writeString(directory.resolve("m.full.log"), "BUILD");
        for (String path : List.of("src/test/java/p/TwoTest.java", "src/test/groovy/p/TwoTest.groovy",
                "src/test/java/p/OtherTwoTest.java", "src/test/java/q/TwoTest.java")) {
            Mutant deleting = new Mutant("d", "deleted-test", "SCOPED", new TreeSet<>(),
                    List.of(new Mutant.Edit(path, null, null)));
            Result result = ProveMutations.crossCheck(null, false, deleting, INVENTORY, new TreeSet<>(Set.of(ONE)),
                    directory.resolve("m.full.log"), new TreeMap<>(), () -> withoutTwo);
            assertEquals(path.contains("/p/Two") ? Outcome.PASSED : Outcome.FAILED, result.outcome(), path);
        }
        assertFalse(new Mutant("e", "edited-test", "SCOPED", new TreeSet<>(),
                List.of(new Mutant.Edit("src/test/java/p/TwoTest.java", "a", "b"))).deletes("p.TwoTest"));
    }

    /** Also if it did so after the last report, when everything looks complete, and also without an archive. */
    @Test
    void aCompleteRunThatLostItsDaemonNeverPasses() throws Exception {
        // Not UTF-8, as a log on Windows can be.
        Files.write(directory.resolve("m.full.log"), "\u00e9 Gradle build daemon disappeared unexpectedly"
                .getBytes(StandardCharsets.ISO_8859_1));
        CompleteRuns archive = archive();
        for (CompleteRuns used : new CompleteRuns[] {null, archive}) {
            Result lost = crossCheck(used, false, RED, Set.of(ONE));
            assertEquals(Outcome.FAILED, lost.outcome());
            assertTrue(lost.problem().contains("lost its daemon"), lost.problem());
        }
        assertNull(archive.find(MUTANT, TASKS));
        assertEquals(Outcome.ESCAPED, crossCheck(archive, false, RED, Set.of(TWO)).outcome(), "what it showed holds");
        assertNull(archive.find(MUTANT, TASKS));

        archive.store(MUTANT, TASKS, RED);
        Result control = crossCheck(archive, true, RED, Set.of(ONE));
        assertEquals(Outcome.FAILED, control.outcome());
        assertFalse(control.data().containsKey("control"), "it has confirmed nothing");
    }

    /** With the single repetition that a lost daemon gets. */
    @Test
    void aCompleteRunThatLostItsDaemonIsRepeatedOnce() throws Exception {
        CompleteRuns archive = archive();
        int before = runs;
        Result second = ProveMutations.repeatedAfterALoss(directory, "m", () -> {
            Files.writeString(directory.resolve("m.full.log"),
                    runs == before ? "Gradle build daemon disappeared unexpectedly" : "BUILD");
            return crossCheck(archive, false, RED, Set.of(ONE));
        });
        assertEquals(Outcome.PASSED, second.outcome());
        assertTrue(second.data().containsKey("repeated"));
        assertEquals(before + 2, runs);
        assertNotNull(archive.find(MUTANT, TASKS), "the second run is complete");
    }

    @Test
    void theCommitChoosesTheControls() throws IOException {
        CompleteRuns archive = archive();
        List<Mutant> mutants = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            mutants.add(mutant("m" + i, "wrong " + i));
        }
        assertEquals(Set.of(), archive.controls(mutants, TASKS, "c1"), "nothing to repeat");
        for (Mutant mutant : mutants.subList(0, 30)) {
            archive.store(mutant, TASKS, RED);
        }
        SortedSet<String> controls = archive.controls(mutants, TASKS, "c1");
        assertEquals(CompleteRuns.CONTROLS, controls.size());
        assertEquals(controls, archive.controls(mutants.reversed(), TASKS, "c1"));
        assertNotEquals(controls, archive.controls(mutants, TASKS, "c2"));
        assertTrue(mutants.subList(0, 30).stream().map(Mutant::id).toList().containsAll(controls));
    }

    private Result check(CompleteRuns archive, boolean control, Run live, Set<String> selected) throws IOException {
        Files.writeString(directory.resolve("m.full.log"), "BUILD");
        return crossCheck(archive, control, live, selected);
    }

    private Result crossCheck(CompleteRuns archive, boolean control, Run live, Set<String> selected)
            throws IOException {
        SortedMap<String, Object> data = new TreeMap<>(Map.of("id", "m"));
        try {
            return ProveMutations.crossCheck(archive, control, MUTANT, INVENTORY, new TreeSet<>(selected),
                    directory.resolve("m.full.log"), data, () -> {
                        runs++;
                        return live;
                    });
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** With this content instead, and only then, the archive has nothing. */
    private void differs(String file, String content) throws IOException {
        Path path = directory.resolve(file);
        String before = Files.exists(path) ? Files.readString(path) : null;
        write(file, content);
        assertNull(archive().find(MUTANT, TASKS), file);
        if (before == null) {
            Files.delete(path);
        } else {
            Files.writeString(path, before);
        }
        assertNotNull(archive().find(MUTANT, TASKS), file + " as before");
    }

    private CompleteRuns archive() throws IOException {
        return new CompleteRuns(directory.resolve("archive"), Influences.of(root, template, "0.1", environment));
    }

    private Path entry() throws IOException {
        try (Stream<Path> files = Files.list(directory.resolve("archive/runs"))) {
            return files.findFirst().orElseThrow();
        }
    }

    private static Map<String, Object> content(String entry) {
        return new TreeMap<>(CanonicalJson.object(CanonicalJson.parseObject(entry).get("content"), "content"));
    }

    private void write(String file, String content) throws IOException {
        Path path = directory.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static Run run(int exit, String... red) {
        return new Run(new TreeSet<>(Set.of(ONE, TWO)), new TreeSet<>(Set.of(red)), exit, "c0");
    }

    private static Mutant mutant(String id, String replacement) {
        return new Mutant(id, "string", MutantGenerator.GENERATED, new TreeSet<>(),
                List.of(new Mutant.Edit("src/main/java/A.java", "right", replacement)));
    }
}
