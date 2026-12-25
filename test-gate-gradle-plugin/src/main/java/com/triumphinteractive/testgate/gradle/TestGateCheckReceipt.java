package com.triumphinteractive.testgate.gradle;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.inject.Inject;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/**
 * Checks the receipt of a gate run, for a job that releases what the run tested. It reads two files and the Git
 * repository: it does not compile, plan, run, or delete anything, and it does not turn the gate on.
 */
@UntrackedTask(because = "Depends on the state of the Git repository and on a key in the environment")
public abstract class TestGateCheckReceipt extends EngineTask {

    private static final List<String> RELEASABLE_MODES = List.of("authoritative", "preflight");
    private static final Pattern FULL_COMMIT_ID = Pattern.compile("(?i)[0-9a-f]{40}|[0-9a-f]{64}");

    private final ProjectLayoutSpec projectLayout;

    @Inject
    public TestGateCheckReceipt(ObjectFactory objects) {
        projectLayout = objects.newInstance(ProjectLayoutSpec.class);
    }

    /** Not an input, because an input would build the directories that it names. */
    @Internal
    public ProjectLayoutSpec getProjectLayout() {
        return projectLayout;
    }

    @Internal
    public abstract RegularFileProperty getReceiptFile();

    @Internal
    public abstract RegularFileProperty getSelectionFile();

    @Option(option = "receipt", description = "The receipt to check, relative to the project directory. "
            + "Default: the receipt of the last run.")
    public void setReceipt(String path) {
        getReceiptFile().set(projectLayout.getProjectDirectory().file(path));
    }

    @Option(option = "selection", description = "The plan that the receipt belongs to, relative to the project "
            + "directory. Default: the plan of the last run.")
    public void setSelection(String path) {
        getSelectionFile().set(projectLayout.getProjectDirectory().file(path));
    }

    @Internal
    @Option(option = "require-hmac", description = "Accepts only a receipt that is sealed with the key in the "
            + "environment variable TEST_GATE_SEAL_KEY.")
    public abstract Property<Boolean> getRequireHmac();

    @Internal
    @Option(option = "commit", description = "The full id of the commit that the receipt must be about. "
            + "Default: HEAD.")
    public abstract Property<String> getCommit();

    @Internal
    @Option(option = "allow-dirty", description = "Accepts a receipt of a working tree with uncommitted changes.")
    public abstract Property<Boolean> getAllowDirty();

    @Internal
    @Option(option = "accept-mode", description = "A mode that the run may have had. Repeat the option for several. "
            + "Default: authoritative and preflight, because a run in shadow mode proves less.")
    public abstract ListProperty<String> getAcceptedModes();

    @TaskAction
    void check() {
        List<String> modes = getAcceptedModes().get().isEmpty() ? RELEASABLE_MODES : getAcceptedModes().get();
        for (String mode : modes) {
            if (!TestGatePlan.MODES.contains(mode)) {
                throw new GradleException("--accept-mode " + mode + " is not a mode of the test gate. The modes are "
                        + new TreeSet<>(TestGatePlan.MODES) + ".");
            }
        }
        String commit = getCommit().map(String::strip).getOrNull();
        // An empty variable of a release job must not mean "whatever HEAD is".
        if (commit != null && commit.isEmpty()) {
            throw new GradleException("--commit is empty. Name the commit that is released, or leave the option out "
                    + "to compare with HEAD.");
        }
        // The receipt has the full id, and the engine compares the two as they are.
        if (commit != null && !FULL_COMMIT_ID.matcher(commit).matches()) {
            throw new GradleException("--commit must be the full id of a commit, 40 hexadecimal digits (64 in a "
                    + "repository with SHA-256), not '" + commit + "'. A short id, a branch, or a tag can name another "
                    + "commit tomorrow, and a release is about one commit. 'git rev-parse <name>' prints the full id.");
        }
        Map<String, Object> request = new TreeMap<>();
        request.put("receipt", existing(getReceiptFile(), "receipt", "testGateVerify writes it"));
        request.put("selection", existing(getSelectionFile(), "plan", "testGatePlan writes it"));
        request.put("requireSealed", getRequireHmac().getOrElse(false));
        request.put("head", commit == null ? null : commit.toLowerCase(Locale.ROOT));
        request.put("allowDirty", getAllowDirty().getOrElse(false));
        request.put("modes", new TreeSet<>(modes));
        request.put("project", projectLayout.toJson());
        runEngine("check-receipt", request);
    }

    @Override
    String failureHint(String reasons) {
        return "\nThe receipt that was checked: " + getReceiptFile().get().getAsFile();
    }

    private static String existing(RegularFileProperty property, String what, String origin) {
        File file = property.get().getAsFile();
        if (!file.isFile()) {
            throw new GradleException("There is no " + what + " at " + file + " (" + origin
                    + "). A release without it is not covered by the test gate.");
        }
        return path(property);
    }
}
