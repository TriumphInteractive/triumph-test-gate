package com.triumphinteractive.testgate.core.cli;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.TemporaryRepository;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/** A compiled Java project in a Git repository, and requests for it. */
final class EngineProject {

    final TemporaryRepository repo;
    final Path root;
    final Map<String, String> environment = new HashMap<>();
    final Map<String, Object> toolchain = new TreeMap<>(Map.of("java", "21"));
    final Map<String, Object> policy = new TreeMap<>();
    final List<String> gateFiles = new ArrayList<>();
    final List<String> otherGateFiles = new ArrayList<>();
    final Map<String, String> discovery = new TreeMap<>(Map.of("excludes", "[]"));
    final List<String> excluded = new ArrayList<>();
    final List<String> classpath = new ArrayList<>(List.of("junit.jar 1", "library.jar 2"));
    String output;
    String errors;

    EngineProject(Path root) throws Exception {
        this.root = root;
        this.repo = new TemporaryRepository(root);
        for (String name : List.of("baseline/coverage.json", "baseline/graph.json", "baseline/receipt.json",
                "killswitch.json", "killswitch-audit.log")) {
            gateFiles.add(path(".test-gate/" + name));
        }
        policy.putAll(Map.of("alwaysFullRun", List.of(), "disabledRules", List.of(), "ignored", List.of(),
                "escalateOnBootSetTouch", true, "enforceAppendOnlyTestEdits", true, "canaries", List.of(),
                "sourceReadingTests", Map.of()));
    }

    /** Two production classes with one test each, and a recorded baseline that is not committed yet. */
    void createWithBaseline() throws Exception {
        repo.write(".gitignore", "build/\n");
        repo.write("README.md", "# Sample\n");
        repo.write("src/main/java/p/Adder.java", adder("a + b"));
        repo.write("src/main/java/p/Upper.java",
                "package p;\npublic class Upper { public String of(String s) { return s.toUpperCase(); } }\n");
        repo.write("src/test/java/p/AdderTest.java", test("Adder", "one", "new Adder().add(1, 2);"));
        repo.write("src/test/java/p/UpperTest.java", test("Upper", "one", "new Upper().of(\"x\");"));
        repo.commit();
        graph();
        report("AdderTest", "one()");
        report("UpperTest", "one()");
        shard("Adder", "Upper");
        expect(0, "merge", mergeRequest());
    }

    /** Writes what the recorder would: every test ran the class that it is named after. */
    void shard(String... subjects) throws IOException {
        Map<String, Object> classes = new TreeMap<>();
        Map<String, Object> tests = new TreeMap<>();
        for (String subject : subjects) {
            classes.put("p/" + subject, Digests.sha256(root.resolve("build/classes/main/p/" + subject + ".class")));
            tests.put("p." + subject + "Test", List.of("p/" + subject));
        }
        Map<String, Object> shard = new TreeMap<>(Map.of("schemaVersion", 1, "task", ":test", "complete", true,
                "uncertain", List.of(), "classes", classes, "boot", Map.of(), "initialized", List.of(), "tests", tests));
        shard.put("contextTests", List.of());
        shard.put("stats", Map.of("boots", 0, "evictions", 0, "reboots", 0, "gapFlushes", 0, "millis", 1));
        CanonicalJson.writeFile(root.resolve("build/shards/worker-1-1.json"), shard);
        repo.write("build/recorded", "recording\n");
    }

    static String adder(String expression) {
        return "package p;\npublic class Adder {\n    public int add(int a, int b) { return " + expression + "; }\n}\n";
    }

    static String test(String subject, String method, String body) {
        return "package p;\nimport org.junit.jupiter.api.Test;\nclass " + subject + "Test {\n    @Test void " + method
                + "() { " + body + " }\n}\n";
    }

    /**
     * Runs the method {@code one} of a compiled test class of the package {@code p} for real, with the classes of the
     * project on the class path.
     *
     * @return what the test threw, or {@code null} if it passed
     */
    Throwable runTest(String simpleName) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        URL[] classes = {root.resolve("build/classes/main").toUri().toURL(),
                root.resolve("build/classes/test").toUri().toURL()};
        try (URLClassLoader loader = new URLClassLoader(classes, before)) {
            thread.setContextClassLoader(loader);
            Class<?> type = loader.loadClass("p." + simpleName);
            Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Method test = type.getDeclaredMethod("one");
            test.setAccessible(true);
            test.invoke(constructor.newInstance());
            return null;
        } catch (InvocationTargetException e) {
            return e.getCause();
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    /** Puts the files below {@code src} back to the commit, and compiles them. */
    void restoreSources() throws Exception {
        repo.git("checkout", "-q", "--", "src");
        repo.git("clean", "-q", "-f", "-d", "--", "src");
        graph();
    }

    void graph() throws Exception {
        compile();
        expect(0, "graph", graphRequest());
    }

    Map<String, Object> graphRequest() {
        Map<String, Object> request = with("output", path("build/graph.json"));
        request.put("gateFiles", gateFiles);
        return request;
    }

    Map<String, Object> planRequest() {
        Map<String, Object> request = with("mode", "authoritative");
        request.put("forceFull", false);
        request.put("baseRef", "origin/main");
        request.put("headGraph", path("build/graph.json"));
        request.put("baseline", new TreeMap<>(Map.of("coverage", path(".test-gate/baseline/coverage.json"), "graph",
                path(".test-gate/baseline/graph.json"), "receipt", path(".test-gate/baseline/receipt.json"),
                "requireSealed", true)));
        request.put("toolchain", toolchain);
        request.put("testTasks", testTasks());
        request.put("policy", policy);
        request.put("killSwitch", path(".test-gate/killswitch.json"));
        request.put("auditLog", path(".test-gate/killswitch-audit.log"));
        request.put("otherGateFiles", otherGateFiles);
        request.put("output", path("build/selection.json"));
        return request;
    }

    Map<String, Object> mergeRequest() {
        Map<String, Object> request = with("headGraph", path("build/graph.json"));
        request.put("gateFiles", gateFiles);
        request.put("shards", path("build/shards"));
        request.put("junitXml", Map.of(":test", path("build/results")));
        request.put("recordingId", "recording");
        request.put("executions", Map.of(":test", path("build/recorded")));
        request.put("testTasks", testTasks());
        request.put("toolchain", toolchain);
        request.put("outputCoverage", path(".test-gate/baseline/coverage.json"));
        request.put("outputGraph", path(".test-gate/baseline/graph.json"));
        request.put("outputReceipt", path(".test-gate/baseline/receipt.json"));
        return request;
    }

    private Map<String, Object> testTasks() {
        return Map.of(":test", Map.of("discovery", discovery, "excluded", excluded, "classpath", classpath));
    }

    Map<String, Object> verifyRequest() {
        Map<String, Object> request = with("selection", path("build/selection.json"));
        request.put("headGraph", path("build/graph.json"));
        request.put("baselineCoverage", path(".test-gate/baseline/coverage.json"));
        request.put("junitXml", Map.of(":test", path("build/results")));
        request.put("executions", Map.of(":test", path("build/marker")));
        request.put("toolchain", toolchain);
        request.put("killSwitch", path(".test-gate/killswitch.json"));
        request.put("auditLog", path(".test-gate/killswitch-audit.log"));
        request.put("otherGateFiles", otherGateFiles);
        request.put("tripOnMissedFailure", true);
        request.put("infrastructureFailures", List.of());
        request.put("output", path("build/receipt.json"));
        return request;
    }

    Map<String, Object> checkReceiptRequest() {
        Map<String, Object> request = with("receipt", path("build/receipt.json"));
        request.put("selection", path("build/selection.json"));
        request.put("requireSealed", false);
        request.put("head", null);
        request.put("allowDirty", false);
        request.put("modes", List.of("authoritative"));
        return request;
    }

    /** Plans, and returns the selection. */
    Map<String, Object> plan() throws Exception {
        expect(0, "plan", planRequest());
        return json("build/selection.json");
    }

    /** Pretends that the test task ran for the current plan; the results come from {@link #report}. */
    void clearResults() throws Exception {
        Path results = root.resolve("build/results");
        if (Files.exists(results)) {
            try (Stream<Path> files = Files.list(results)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
        }
        repo.write("build/marker", json("build/selection.json").get("planId") + "\n");
    }

    void report(String test, String... methods) throws IOException {
        StringBuilder xml = new StringBuilder("<testsuite name=\"p." + test + "\">\n");
        for (String method : methods) {
            boolean failed = method.startsWith("!");
            xml.append("<testcase name=\"").append(failed ? method.substring(1) : method).append("\" classname=\"p.")
                    .append(test).append("\">").append(failed ? "<failure/>" : "").append("</testcase>\n");
        }
        repo.write("build/results/TEST-p." + test + ".xml", xml.append("</testsuite>\n").toString());
    }

    void expect(int exitCode, String command, Map<String, Object> request) throws Exception {
        Path file = root.resolve("build/request.json");
        CanonicalJson.writeFile(file, request);
        int actual = run(command, "--request", file.toString());
        if (actual != exitCode) {
            throw new AssertionError(command + " returned " + actual + "\n" + output + errors);
        }
    }

    int run(String... arguments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exitCode = Main.run(arguments, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                Clock.fixed(Instant.parse("2030-01-02T03:04:05Z"), ZoneOffset.UTC));
        output = out.toString(StandardCharsets.UTF_8);
        errors = err.toString(StandardCharsets.UTF_8);
        return exitCode;
    }

    Map<String, Object> json(String path) throws IOException {
        return CanonicalJson.readFile(root.resolve(path));
    }

    String path(String relative) {
        return root.resolve(relative).toString();
    }

    Map<String, Object> with(String member, Object value) {
        Map<String, Object> request = new TreeMap<>();
        request.put("schemaVersion", 1);
        request.put(member, value);
        Map<String, Object> project = new TreeMap<>();
        project.put("repoRoot", root.toString());
        project.put("projectDir", root.toString());
        project.put("mainClassDirs", List.of(path("build/classes/main")));
        project.put("testClassDirs", Map.of(":test", List.of(path("build/classes/test"))));
        project.put("mainSourceDirs", List.of(path("src/main/java")));
        project.put("testSourceDirs", List.of(path("src/test/java")));
        project.put("mainResourceDirs", List.of(path("src/main/resources")));
        project.put("testResourceDirs", List.of(path("src/test/resources")));
        project.put("adapters", List.of());
        request.put("project", project);
        return request;
    }

    private void compile() throws IOException {
        Path classes = root.resolve("build/classes");
        if (Files.exists(classes)) {
            try (Stream<Path> files = Files.walk(classes)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
        String classPath = System.getProperty("java.class.path");
        compile("main", classPath);
        compile("test", classes.resolve("main") + System.getProperty("path.separator") + classPath);
    }

    private void compile(String set, String classPath) throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.walk(root.resolve("src/" + set + "/java"))) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        Path output = Files.createDirectories(root.resolve("build/classes/" + set));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StringWriter messages = new StringWriter();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, null)) {
            List<String> options = List.of("-proc:none", "-d", output.toString(), "-cp", classPath);
            if (!compiler.getTask(messages, manager, null, options, null, manager.getJavaFileObjectsFromPaths(sources))
                    .call()) {
                throw new IllegalStateException(messages.toString());
            }
        }
    }
}
