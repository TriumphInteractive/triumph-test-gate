package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.triumphinteractive.testgate.runtime.RecorderCalls;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import org.springframework.test.context.cache.ContextCache;
import org.springframework.test.context.cache.ContextCacheUtils;
import org.springframework.test.context.cache.DefaultContextCache;

/**
 * Runs real test classes with the real TestContext framework, first without and then with recording. Everything that is
 * not a call of the recorder must be the same both times: contexts, tests, and the order of all of them.
 *
 * <p>The JVM of these tests has the recording agent, but the calls of the observed classes go to a log. Notation:
 * {@code ->} and {@code <-} open and close a boot window. A class that uses a context is reported at its first use.
 */
final class SpringRun {

    private static final String PACKAGE = "com.triumphinteractive.testgate.spring.boot.fixtures.";
    private static final List<String> RECORDER_CALLS = List.of("-> ", "<- ", "+> ", "<+ ", "context test ", "uncertain ");

    private final Map<String, String> springProperties = new LinkedHashMap<>();
    private final Map<String, String> junitProperties = new LinkedHashMap<>();
    private boolean lifecycle;
    private final Map<String, Integer> statistics = new TreeMap<>();
    private volatile String running;
    private String reported;

    SpringRun() {
        springProperties.put(ContextCache.CONTEXT_CACHE_PAUSE_PROPERTY_NAME, "never");
        junitProperties.put("junit.jupiter.testmethod.order.default", "org.junit.jupiter.api.MethodOrderer$MethodName");
    }

    /** Also report start and stop of lifecycle beans. */
    SpringRun pausing(String mode) {
        lifecycle = true;
        return spring(ContextCache.CONTEXT_CACHE_PAUSE_PROPERTY_NAME, mode);
    }

    SpringRun maxSize(int size) {
        return spring(ContextCache.MAX_CONTEXT_CACHE_SIZE_PROPERTY_NAME, Integer.toString(size));
    }

    SpringRun spring(String name, String value) {
        springProperties.put(name, value);
        return this;
    }

    SpringRun junit(String name, String value) {
        junitProperties.put(name, value);
        return this;
    }

    /** Boots, reboots, and evictions of the last run with recording. */
    List<Integer> statistics() {
        return List.of(statistics.getOrDefault("booted", 0), statistics.getOrDefault("rebooted", 0),
                statistics.getOrDefault("evicted", 0));
    }

    List<String> run(String... classes) {
        List<String> without = execute(false, classes);
        List<String> with = execute(true, classes);
        assertTrue(without.stream().noneMatch(SpringRun::isRecorderCall), () -> "Not inert: " + without);
        assertEquals(String.join("\n", without),
                String.join("\n", with.stream().filter(event -> !isRecorderCall(event)).toList()));
        return with;
    }

    /** For runs whose order of events is not defined. */
    List<String> execute(boolean recording, String... classes) {
        springProperties.forEach(System::setProperty);
        try {
            resetSpringCache();
            Events.LOG.clear();
            Events.NeedsResource.resourceUp = false;
            statistics.clear();
            reported = null;
            RecorderCalls.install(recording, this::log);
            launch(classes);
            List<String> events = new ArrayList<>(Events.LOG);
            // A bean factory asks itself about every bean when a context starts, stops, or closes. These windows are empty.
            for (int i = events.size() - 2; i >= 0; i--) {
                if (events.get(i).startsWith("+> ") && events.get(i + 1).equals("<+ " + events.get(i).substring(3))) {
                    events.subList(i, i + 2).clear();
                }
            }
            if (!lifecycle) {
                events.removeIf(event -> event.startsWith("start ") && !event.equals("start resource")
                        || event.startsWith("stop "));
            }
            return events;
        }
        finally {
            RecorderCalls.uninstall();
            springProperties.keySet().forEach(System::clearProperty);
        }
    }

    private synchronized void log(String call) {
        switch (call) {
            case "booted", "rebooted", "evicted" -> statistics.merge(call, 1, Integer::sum);
            case "context used" -> {
                if (!running.equals(reported)) {
                    reported = running;
                    Events.add("context test " + running);
                }
            }
            default -> Events.add(call);
        }
    }

    private void launch(String... classes) {
        LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
        for (String name : classes) {
            request.selectors(selectClass(PACKAGE + name));
        }
        request.configurationParameters(junitProperties);
        Launcher launcher = LauncherFactory.create(LauncherConfig.builder()
                .enableTestExecutionListenerAutoRegistration(false)
                .enableLauncherSessionListenerAutoRegistration(false)
                .build());
        LauncherDiscoveryRequest built = request.build();
        launcher.execute(built, new Boundaries());
    }

    private static boolean isRecorderCall(String event) {
        return RECORDER_CALLS.stream().anyMatch(event::startsWith);
    }

    /** Spring reads its limits only once per JVM, so set them in place. */
    private static void resetSpringCache() {
        try {
            Field cacheField = Class.forName("org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate")
                    .getDeclaredField("defaultContextCache");
            cacheField.setAccessible(true);
            DefaultContextCache cache = (DefaultContextCache) cacheField.get(null);
            cache.reset();
            set(cache, "maxSize", ContextCacheUtils.retrieveMaxCacheSize());
            set(cache, "pauseMode", ContextCacheUtils.retrievePauseMode());
        }
        catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static String simple(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private final class Boundaries implements TestExecutionListener {

        private TestPlan plan;

        @Override
        public void testPlanExecutionStarted(TestPlan testPlan) {
            plan = testPlan;
        }

        @Override
        public void executionStarted(TestIdentifier test) {
            if (isTopLevelClass(test)) {
                running = simple(((ClassSource) test.getSource().get()).getClassName());
                Events.add("[ " + running);
            }
        }

        @Override
        public void executionFinished(TestIdentifier test, TestExecutionResult result) {
            if (result.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
                Events.add("failed " + test.getDisplayName());
            }
            if (isTopLevelClass(test)) {
                Events.add("] " + simple(((ClassSource) test.getSource().get()).getClassName()));
            }
        }

        private boolean isTopLevelClass(TestIdentifier test) {
            return test.getType() == TestDescriptor.Type.CONTAINER
                    && plan.getParent(test).filter(parent -> parent.getParentId().isEmpty()).isPresent();
        }
    }
}
