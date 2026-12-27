package com.triumphinteractive.testgate.gradle;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The way to a project with gradle/verification-metadata.xml that the documentation describes. */
class VerificationMetadataTest {

    private static final String METADATA = "gradle/verification-metadata.xml";

    @TempDir
    Path directory;

    @Test
    void oneCommandAddsTheChecksumsForARecordingAndAGateRun() throws Exception {
        RealEngineTest fixture = new RealEngineTest();
        fixture.directory = directory;
        TestProject project = fixture.fixture("").withoutConfigurationCache();
        project.write(METADATA, """
                <?xml version="1.0" encoding="UTF-8"?>
                <verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
                   <configuration>
                      <verify-metadata>true</verify-metadata>
                      <verify-signatures>false</verify-signatures>
                   </configuration>
                   <components/>
                </verification-metadata>
                """);
        BuildResult without = project.fail("help");
        assertTrue(without.getOutput().contains("Dependency verification failed"), without.getOutput());

        project.run("--write-verification-metadata", "sha256", "testGatePlan");
        String metadata = project.read(METADATA);
        // The recorder too, although only a recording uses it.
        for (String module : List.of("test-gate-gradle-plugin", "test-gate-core", "test-gate-runtime")) {
            assertTrue(metadata.contains("<artifact name=\"" + module + "-" + TestProject.VERSION + ".jar\">"), metadata);
        }
        RealEngineClassPathTest.commit(directory);
        project.run("testGateMergeCoverage", "-PtestGateCollect=true");
        project.run("testGateVerify");
        assertTrue(project.passed());
    }
}
