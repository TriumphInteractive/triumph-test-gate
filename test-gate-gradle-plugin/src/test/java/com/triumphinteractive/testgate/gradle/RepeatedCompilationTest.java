package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepeatedCompilationTest {

    private static final String SPEC = "src/test/groovy/demo/WordSpec.groovy";
    private static final String TEXT = """
            package demo
            class WordSpec extends spock.lang.Specification {
                def "length"() {
                    expect:
                    ['word'].collect { new Word().say().size() } == [4]
                }
            }
            """;
    private static final String SELECTION = "build/test-gate/selection.json";

    @Test
    void separateCompilersOfOneSpecification(@TempDir Path directory) throws Exception {
        TestProject project = RealEngineResultsTest.project(directory, "id 'groovy'", """
                dependencies { testImplementation 'org.spockframework:spock-core:2.4-groovy-5.0' }
                sourceSets {
                    alternate {
                        groovy.srcDirs = ['src/test/groovy']
                        compileClasspath = sourceSets.test.compileClasspath
                        runtimeClasspath = output + sourceSets.main.output + configurations.testRuntimeClasspath
                    }
                }
                compileAlternateGroovy { groovyOptions.optimizationOptions.indy = false }
                tasks.register('alternateTest', Test) {
                    testClassesDirs = sourceSets.alternate.output.classesDirs
                    classpath = sourceSets.alternate.runtimeClasspath
                }
                tasks.withType(Test).configureEach { useJUnitPlatform() }
                testGate.testTasks = ['test', 'alternateTest']
                testGate.policy.alwaysFullRun.enforceAppendOnlyTestEdits = true
                """);
        project.write(SPEC, TEXT);
        RealEngineClassPathTest.commit(directory);
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        Path output = directory.resolve("build/classes/groovy");
        try (var files = Files.list(output.resolve("test/demo"))) {
            Path closure = files.filter(file -> file.toString().contains("closure")).findFirst().orElseThrow();
            assertTrue(Files.mismatch(closure, output.resolve("alternate/demo").resolve(closure.getFileName())) >= 0);
        }
        project.run("testGateVerify");
        assertSelected(project, List.of());
        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("ward"));
        project.run("testGateVerify");
        assertSelected(project, List.of("demo.WordSpec"));

        project.write(RealEngineResultsTest.WORD, RealEngineResultsTest.word("word"));
        project.write(SPEC, TEXT.replace("    def", "    def \"extra\"() { expect: [1].collect { it } == [1] }\n    def"));
        project.run("testGateVerify");
        assertSelected(project, List.of("demo.WordSpec"));
        project.write(SPEC, TEXT.replace("== [4]", "!= [0]"));
        project.run("testGateVerify");
        assertEquals("FULL", project.json(SELECTION).get("decision"));
        assertTrue(project.read(SELECTION).contains("TEST_WEAKENED"), project.read(SELECTION));
        assertTrue(project.passed());
    }

    private static void assertSelected(TestProject project, List<String> expected) {
        assertTrue(project.passed());
        assertEquals("SCOPED", project.json(SELECTION).get("decision"), project.read(SELECTION));
        assertEquals(Map.of(":test", expected, ":alternateTest", expected), project.json(SELECTION).get("selectedTests"));
    }
}
