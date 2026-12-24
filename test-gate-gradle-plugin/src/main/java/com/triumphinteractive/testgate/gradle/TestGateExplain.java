package com.triumphinteractive.testgate.gradle;

import java.util.Map;
import java.util.TreeMap;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/** Shows how a file and a test are connected. */
@UntrackedTask(because = "Prints to the console")
public abstract class TestGateExplain extends ProjectEngineTask {

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getHeadGraph();

    @Internal
    public abstract RegularFileProperty getBaselineCoverage();

    @Internal
    public abstract RegularFileProperty getBaselineGraph();

    @Internal
    public abstract RegularFileProperty getBaselineReceipt();

    @Input
    public abstract Property<Boolean> getRequireSealed();

    @Input
    @Optional
    @Option(option = "file", description = "File to explain, relative to the root of the Git repository.")
    public abstract Property<String> getFile();

    @Input
    @Optional
    @Option(option = "test", description = "Fully qualified name of the test class to explain.")
    public abstract Property<String> getTest();

    @TaskAction
    void explain() {
        if (!getFile().isPresent() && !getTest().isPresent()) {
            throw new GradleException("testGateExplain needs --file, --test, or both.");
        }
        Map<String, Object> request = new TreeMap<>();
        request.put("headGraph", path(getHeadGraph()));
        request.put("baseline", TestGatePlan.baseline(getBaselineCoverage(), getBaselineGraph(), getBaselineReceipt(),
                getRequireSealed()));
        request.put("file", getFile().map(file -> file.replace('\\', '/')).getOrNull());
        request.put("test", getTest().getOrNull());
        runProjectEngine("explain", request);
    }
}
