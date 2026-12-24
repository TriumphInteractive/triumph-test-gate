package com.triumphinteractive.testgate.spring.boot;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.aot.AotDetector;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRestartedEvent;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.cache.ContextCacheUtils;

/**
 * Tells the recorder when application contexts boot. There is one instance per JVM, like Spring's context cache.
 *
 * <p>The listeners open a window around a load that is about to happen. A load or restart that Spring starts elsewhere
 * (constructor injection, {@code @BeforeAll} parameters, custom listeners) is noticed by the context customizer, and the
 * segment that runs at that moment is credited to the boot set as a whole.
 */
final class BootIsolation {

    private static final String CONTEXT_CACHE = "org.springframework.test.context.cache.DefaultContextCache";

    private static volatile BootIsolation current;

    private final BootRecorder recorder;
    private final ContextCacheMirror mirror;
    /** Held while a window is open. The customizer never waits for it, because its thread holds Spring's cache lock. */
    private final ReentrantLock window = new ReentrantLock();
    private final AtomicBoolean aotReported = new AtomicBoolean();
    private final ThreadLocal<Class<?>> outermost = new ThreadLocal<>();
    /** Guarded by this object. */
    private ContextCacheMirror.Statistics reported = new ContextCacheMirror.Statistics(0, 0, 0, 0, 0);
    /** The running segment contains a boot. The next hook opens a window to end the segment. */
    private volatile boolean segmentContainsBoot;

    BootIsolation(BootRecorder recorder, ContextCacheMirror mirror) {
        this.recorder = recorder;
        this.mirror = mirror;
    }

    static BootIsolation current() {
        BootIsolation result = current;
        if (result == null) {
            synchronized (BootIsolation.class) {
                result = current;
                if (result == null) {
                    result = create(BootRecorder.Current.INSTANCE);
                    current = result;
                }
            }
        }
        return result;
    }

    static BootIsolation create(BootRecorder recorder) {
        return new BootIsolation(recorder,
                new ContextCacheMirror(ContextCacheUtils.retrieveMaxCacheSize(), ContextCacheUtils.retrievePauseMode()));
    }

    /** For tests. */
    static void install(BootIsolation isolation) {
        current = isolation;
    }

    ContextCacheMirror mirror() {
        return mirror;
    }

    boolean enabled() {
        return recorder.enabled();
    }

    void classStarted(Class<?> testClass) {
        if (!isInner(testClass) || outermost.get() == null) {
            outermost.set(testClass);
        }
        contextTest(testClass);
    }

    void classFinished(TestContext testContext) {
        Class<?> testClass = testContext.getTestClass();
        MergedContextConfiguration key = configurationOf(testContext);
        if (key != null) {
            mirror.released(key, testClass);
        }
        mirror.forgetClosed();
        if (testClass == outermost.get()) {
            outermost.remove();
        }
    }

    /** Call only at a point where Spring itself is going to ask for the context next. */
    void enter(TestContext testContext) {
        Class<?> testClass = testContext.getTestClass();
        contextTest(testClass);
        if (window.isHeldByCurrentThread()) {
            return;
        }
        MergedContextConfiguration key = configurationOf(testContext);
        if (enterWithoutWindow(testContext, key)) {
            return;
        }
        window.lock();
        try {
            // Another thread may have loaded the context in the meantime.
            if (enterWithoutWindow(testContext, key)) {
                return;
            }
            boolean hit = testContext.hasApplicationContext();
            String id = idOf(testContext, key);
            if (!hit && key != null) {
                mirror.loading(key);
            }
            segmentContainsBoot = false;
            recorder.bootStarted(id);
            try {
                ApplicationContext context = testContext.getApplicationContext();
                if (key != null) {
                    mirror.loaded(key, context, testClass, hit);
                }
            }
            catch (Throwable ex) {
                if (key != null) {
                    mirror.failed(key);
                }
                throw ex;
            }
            finally {
                recorder.bootFinished(id);
                reportStatistics();
            }
        }
        finally {
            window.unlock();
        }
    }

    private boolean enterWithoutWindow(TestContext testContext, MergedContextConfiguration key) {
        if (key == null || segmentContainsBoot || !testContext.hasApplicationContext() || mirror.hitNeedsWindow(key)) {
            return false;
        }
        mirror.used(key, testContext.getTestClass());
        return true;
    }

    /** Runs after everything else that Spring does after a test method, {@code @DirtiesContext} included. */
    void methodFinished(TestContext testContext) {
        mirror.forgetClosed();
        MergedContextConfiguration key = configurationOf(testContext);
        if (key != null && mirror.wasDetected(key) && !testContext.hasApplicationContext()
                && !window.isHeldByCurrentThread()) {
            // The reboot will be noticed late again. End the segment here, so that it does not include this method.
            window.lock();
            try {
                segmentContainsBoot = false;
                recorder.endSegment();
            }
            finally {
                window.unlock();
            }
        }
    }

    void contextTest(Class<?> testClass) {
        if (AotDetector.useGeneratedArtifacts() && aotReported.compareAndSet(false, true)) {
            recorder.uncertain("Spring AOT mode is not supported: contexts come from generated code and skip our customizer");
        }
        // Every time: the same class can lend its configuration to several running ones.
        recorder.contextUsed(ownerOf(testClass).getName());
    }

    void contextCreated(ConfigurableApplicationContext context, MergedContextConfiguration key) {
        boolean inWindow = window.isHeldByCurrentThread();
        mirror.created(key, context, !inWindow);
        String id = mirror.id(key);
        context.addApplicationListener(new RestartListener(this, context, id));
        if (!inWindow) {
            detected(id);
        }
        reportStatistics();
    }

    private synchronized void reportStatistics() {
        ContextCacheMirror.Statistics now = mirror.statistics();
        for (int i = reported.boots(); i < now.boots(); i++) {
            recorder.contextBooted();
        }
        for (int i = reported.reboots(); i < now.reboots(); i++) {
            recorder.contextRebooted();
        }
        for (int i = reported.evictions(); i < now.evictions(); i++) {
            recorder.contextEvicted();
        }
        reported = now;
    }

    private void detected(String id) {
        if (window.isLocked()) {
            recorder.uncertain("Application contexts were loaded by two threads at the same time: " + id);
        }
        else {
            recorder.bootDetected(id);
            segmentContainsBoot = true;
        }
    }

    private String idOf(TestContext testContext, MergedContextConfiguration key) {
        return key != null ? mirror.id(key) : "context of " + testContext.getTestClass().getName();
    }

    private Class<?> ownerOf(Class<?> testClass) {
        // A @Nested class can be inherited; it then runs as a part of the subclass.
        if (isInner(testClass) && outermost.get() != null) {
            testClass = outermost.get();
        }
        while (testClass.getEnclosingClass() != null) {
            testClass = testClass.getEnclosingClass();
        }
        return testClass;
    }

    private static boolean isInner(Class<?> type) {
        return type.isMemberClass() && !Modifier.isStatic(type.getModifiers());
    }

    /** Spring does not publish the cache key of a test. Without it, every use of the context gets a window. */
    private static MergedContextConfiguration configurationOf(TestContext testContext) {
        for (Class<?> type = testContext.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() == MergedContextConfiguration.class && !Modifier.isStatic(field.getModifiers())) {
                    try {
                        field.setAccessible(true);
                        return (MergedContextConfiguration) field.get(testContext);
                    }
                    catch (ReflectiveOperationException | RuntimeException ex) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private record RestartListener(BootIsolation isolation, ApplicationContext context, String id)
            implements ApplicationListener<ContextRestartedEvent> {

        @Override
        public void onApplicationEvent(ContextRestartedEvent event) {
            // The events of a child context arrive here too, and application code may restart a context on its own.
            if (event.getApplicationContext() == context && !isolation.window.isHeldByCurrentThread()
                    && StackWalker.getInstance().walk(frames ->
                            frames.anyMatch(frame -> frame.getClassName().equals(CONTEXT_CACHE)))) {
                isolation.detected(id);
            }
        }
    }
}
