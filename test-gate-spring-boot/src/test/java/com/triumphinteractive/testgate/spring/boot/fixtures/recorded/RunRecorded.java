package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import java.io.PrintWriter;

import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/** Main class of the recorded JVM: runs the named test classes with all registered listeners. */
public final class RunRecorded {

    private RunRecorded() {
    }

    public static void main(String[] classes) {
        LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
        for (String name : classes) {
            request.selectors(selectClass(RunRecorded.class.getPackageName() + "." + name));
        }
        SummaryGeneratingListener summary = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request.build(), summary);
        summary.getSummary().printFailuresTo(new PrintWriter(System.out, true));
        if (summary.getSummary().getTotalFailureCount() == 0
                && summary.getSummary().getTestsSucceededCount() >= classes.length) {
            System.out.println("all passed");
        }
    }
}
