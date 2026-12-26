package sample;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.logging.Level;

import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.LoggingListener;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.reporting.legacy.xml.LegacyXmlReportGeneratingListener;

/**
 * Runs one test plan for each argument after the report directory; an argument is a comma-separated list of classes.
 * With {@code -Dsample.log=true} the output has the start of everything that runs. The listener for it is one of JUnit,
 * because code of the samples would be in the recording.
 */
public final class RunTests {

    private RunTests() {
    }

    public static void main(String[] args) {
        SummaryGeneratingListener summary = new SummaryGeneratingListener();
        PrintWriter out = new PrintWriter(System.out, true);
        TestExecutionListener reports = new LegacyXmlReportGeneratingListener(Path.of(args[0]), out);
        for (String classes : Arrays.copyOfRange(args, 1, args.length)) {
            LauncherConfig.Builder config = LauncherConfig.builder();
            LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
            if (classes.equals("method-engine")) {
                config.enableTestEngineAutoRegistration(false).addTestEngines(new MethodEngine());
            } else {
                request.selectors(Arrays.stream(classes.split(","))
                        .map(name -> DiscoverySelectors.selectClass("sample." + name)).toList());
            }
            if (Boolean.getBoolean("sample.log")) {
                config.addTestExecutionListeners(LoggingListener.forJavaUtilLogging(Level.INFO));
            }
            LauncherDiscoveryRequest built = request.build();
            LauncherFactory.create(config.build()).execute(built, summary, reports);
            summary.getSummary().printFailuresTo(out);
            out.println("PLAN found=" + summary.getSummary().getTestsFoundCount() + " failed="
                    + summary.getSummary().getTotalFailureCount());
        }
    }
}
