package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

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
 * <p>Notation: {@code ->} and {@code <-} open and close a boot window, {@code !!} is a detected boot,
 * {@code --} ends a segment. A context test is reported once.
 */
final class SpringRun {

    private static final String PACKAGE = "com.triumphinteractive.testgate.spring.boot.fixtures.";
    private static final List<String> RECORDER_CALLS = List.of("-> ", "<- ", "!! ", "--", "context test ", "uncertain ");

    private final Map<String, String> springProperties = new LinkedHashMap<>();
    private final Map<String, String> junitProperties = new LinkedHashMap<>();
    private boolean lifecycle;
    private ContextCacheMirror.Statistics statistics;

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

    ContextCacheMirror.Statistics statistics() {
        return statistics;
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
            LoggingRecorder recorder = new LoggingRecorder(recording);
            BootIsolation isolation = BootIsolation.create(recorder);
            BootIsolation.install(isolation);
            launch(classes);
            statistics = isolation.mirror().statistics();
            if (recording) {
                assertEquals(List.of(statistics.boots(), statistics.reboots(), statistics.evictions()),
                        List.of(recorder.boots.get(), recorder.reboots.get(), recorder.evictions.get()));
            }
            List<String> events = new ArrayList<>(Events.LOG);
            if (!lifecycle) {
                events.removeIf(event -> event.startsWith("start ") && !event.equals("start resource")
                        || event.startsWith("stop "));
            }
            return events;
        }
        finally {
            BootIsolation.install(null);
            springProperties.keySet().forEach(System::clearProperty);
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

    private static final class Boundaries implements TestExecutionListener {

        private TestPlan plan;

        @Override
        public void testPlanExecutionStarted(TestPlan testPlan) {
            plan = testPlan;
        }

        @Override
        public void executionStarted(TestIdentifier test) {
            if (isTopLevelClass(test)) {
                Events.add("[ " + simple(((ClassSource) test.getSource().get()).getClassName()));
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

    private static final class LoggingRecorder implements BootRecorder {

        private final boolean enabled;
        private final Set<String> contextTests = ConcurrentHashMap.newKeySet();
        private final AtomicInteger boots = new AtomicInteger();
        private final AtomicInteger reboots = new AtomicInteger();
        private final AtomicInteger evictions = new AtomicInteger();

        private LoggingRecorder(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public void endSegment() {
            Events.add("--");
        }

        @Override
        public void contextBooted() {
            boots.incrementAndGet();
        }

        @Override
        public void contextRebooted() {
            reboots.incrementAndGet();
        }

        @Override
        public void contextEvicted() {
            evictions.incrementAndGet();
        }

        @Override
        public void bootStarted(String contextId) {
            Events.add("-> " + contextId);
        }

        @Override
        public void bootFinished(String contextId) {
            Events.add("<- " + contextId);
        }

        @Override
        public void bootDetected(String contextId) {
            Events.add("!! " + contextId);
        }

        @Override
        public void contextUsed(String testClass) {
            if (contextTests.add(testClass)) {
                Events.add("context test " + simple(testClass));
            }
        }

        @Override
        public void uncertain(String reason) {
            Events.add("uncertain " + reason);
        }
    }
}
