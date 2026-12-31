package com.triumphinteractive.testgate.proof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutantGeneratorTest {

    @TempDir
    Path project;

    private List<Mutant> generate(String path, String source) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return MutantGenerator.generate(project);
    }

    private static String result(List<Mutant> mutants, String id) {
        return mutants.stream().filter(mutant -> mutant.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError(id + " not in " + mutants.stream().map(Mutant::id).toList()))
                .edits().get(0).replacement();
    }

    @Test
    void java() throws IOException {
        List<Mutant> mutants = generate("src/main/java/A.java", """
                class A extends Base {
                    static final int MAX = 5;
                    A() {
                        super(1);
                    }
                    @Name("a") String name(boolean b) { return b == true ? "x" : "y"; }
                    abstract void none();
                }
                """);
        assertEquals(List.of("src/main/java/A.java:2:number", "src/main/java/A.java:4:number",
                "src/main/java/A.java:4:throw", "src/main/java/A.java:6:string", "src/main/java/A.java:6:throw",
                "src/main/java/A.java:6:boolean", "src/main/java/A.java:6:string.2", "src/main/java/A.java:6:string.3"),
                mutants.stream().map(Mutant::id).toList());
        assertTrue(result(mutants, "src/main/java/A.java:2:number").contains("MAX = (5 + 1);"));
        assertTrue(result(mutants, "src/main/java/A.java:4:throw").contains("super(1); if (true) throw"));
        assertTrue(result(mutants, "src/main/java/A.java:6:throw").contains("name(boolean b) { if (true) throw"));
        assertTrue(result(mutants, "src/main/java/A.java:6:string").contains("@Name(\"ax\")"));
        assertTrue(result(mutants, "src/main/java/A.java:6:boolean").contains("b == false ?"));
    }

    @Test
    void groovy() throws IOException {
        String path = "grails-app/taglib/B.groovy";
        List<Mutant> mutants = generate(path, """
                class B {
                    static namespace = 'b'
                    def tag = { attrs ->
                        out << "a ${attrs.x ?: 'none'} z"
                    }
                    def plain(Map m = [:]) {
                        m.key == true ? 1.5G : [key: 2]
                    }
                }
                """);
        assertTrue(result(mutants, path + ":2:string").contains("namespace = 'bx'"));
        assertTrue(result(mutants, path + ":3:throw").contains("attrs -> if (true) throw"));
        assertTrue(result(mutants, path + ":4:string").contains("'nonex'"));
        assertTrue(result(mutants, path + ":4:string.2").contains("} zx\""));
        assertTrue(result(mutants, path + ":6:throw").contains("[:]) { if (true) throw"));
        assertTrue(result(mutants, path + ":7:boolean").contains("== false ?"));
        assertTrue(result(mutants, path + ":7:number").contains("(1.5G + 1)"));
        assertEquals(8, mutants.size());
    }

    @Test
    void templatesChangeAVisibleText() throws IOException {
        Files.createDirectories(project);
        generate("src/main/resources/a.html", """
                <html><head><title>Title</title></head>
                <body><p th:text="${x}">Sample</p><!-- note --><b>Real</b></body></html>
                """);
        generate("grails-app/views/_b.gsp", "<%@ page import=\"a.B\" %>\n<li class=\"x\">${b.name}</li>\n");
        List<Mutant> mutants = generate("grails-app/views/_c.gsp", "Thank you ${name}.\n");
        assertTrue(result(mutants, "src/main/resources/a.html:2:text").contains("Sample</p><!-- note --><b>RealMutant<"));
        assertTrue(result(mutants, "grails-app/views/_b.gsp:2:text").contains("class=\"x\">Mutant${b.name}"));
        assertTrue(result(mutants, "grails-app/views/_c.gsp:1:text").startsWith("ThankMutant you"));
    }

    @Test
    void fixturesGiveUniqueRepeatableMutants() throws IOException {
        for (String app : List.of("spring-boot-app", "spring-boot-projects", "grails-app", "grails-projects",
                "java-library-app")) {
            Path fixture = Path.of(app).toAbsolutePath();
            List<Mutant> mutants = MutantGenerator.generate(fixture);
            assertEquals(mutants, MutantGenerator.generate(fixture));
            Set<String> ids = new HashSet<>();
            for (Mutant mutant : mutants) {
                assertTrue(ids.add(mutant.id()), mutant.id());
                Mutant.Edit edit = mutant.edits().get(0);
                assertFalse(edit.find().equals(edit.replacement()), mutant.id());
            }
            assertTrue(mutants.size() > 50, app + ": " + mutants.size());
        }
    }

    @Test
    void sampleAndShardsAreParts() {
        List<Mutant> all = java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> new Mutant("m" + i, "c", "SCOPED", new TreeSet<>(), List.of())).toList();
        List<Mutant> sample = options("7", "").choose(all);
        assertEquals(7, sample.size());
        assertEquals(sample, all.stream().filter(sample::contains).toList());
        Set<Mutant> union = new HashSet<>(options("7", "1/2").choose(all));
        union.addAll(options("7", "2/2").choose(all));
        assertEquals(new HashSet<>(sample), union);
        assertThrows(IllegalArgumentException.class, () -> options("0", ""));
        assertThrows(IllegalArgumentException.class, () -> options("", "3/2"));
    }

    private static Options options(String sample, String shard) {
        return Options.parse(
                new String[] {".", "1", "app", "grails8", "1", "", "w", "false", "false", sample, shard, "", "1"});
    }
}
