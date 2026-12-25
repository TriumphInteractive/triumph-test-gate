package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConditionalClassTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void productionConditionNamesAClassInTheTestSources(boolean added, @TempDir Path temp) throws Exception {
        EngineProject project = new EngineProject(temp.toRealPath());
        project.createWithBaseline();
        String driver = "src/test/java/optional/Driver.java";
        String source = "package optional; public class Driver {}";
        if (!added) {
            project.repo.write(driver, source);
        }
        project.repo.write("src/main/java/p/OptionalService.java", """
                package p;
                @org.springframework.stereotype.Component
                @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(name = "optional.Driver")
                public class OptionalService {}
                """);
        project.recordUpperTest(EngineProject.test("Upper", "one", """
                new Upper().of("x");
                try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext("p")) {
                    if (context.containsBean("optionalService") == %s) throw new AssertionError("condition flipped");
                }""".formatted(added)));
        if (added) {
            project.repo.write(driver, source);
        } else {
            project.repo.delete(driver);
        }
        var plan = project.planAfterUpperTestBroke("condition flipped");
        assertTrue(EngineProject.codes(plan).contains("DISCOVERABLE_CLASS"), project.output);
        assertEquals("FULL", plan.get("decision"));
        assertTrue(project.output.contains("p.OptionalService has its name"), project.output);
        project.clearResults();
        project.report("AdderTest", "one()");
        project.report("UpperTest", "!one()");
        project.expectRefusedReceipt("TEST_FAILED: p.UpperTest");

        if (added) {
            project.repo.delete(driver);
            project.repo.write("src/test/java/optional/Other.java", "package optional; public class Other {}");
            project.graph();
            assertEquals(List.of(), EngineProject.codes(project.plan()), project.output);
        }
    }
}
