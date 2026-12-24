package com.triumphinteractive.testgate.runtime;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Receives the calls that {@link ContextLoadTransformer} puts into the Spring TestContext framework, and opens a boot
 * window while a context boots or restarts. Public only because the callers are the observed classes.
 *
 * <p>The cache itself says at the start of a load whether it is a hit. A load that misses is a window from its start to
 * its end: that includes evictions, parent contexts, and what Spring Boot runs after the refresh. A hit runs application
 * code only if it pauses unused contexts or restarts paused ones, so only that is a window, and a thread that works in
 * the background of a test is not disturbed by ordinary hits. Pausing or closing outside of a load, for example because
 * of {@code @DirtiesContext}, belongs to the running test.
 */
public final class ContextLoads {

    private static final String DELEGATE = "org.springframework.test.context.CacheAwareContextLoaderDelegate";
    private static final String TEST_CONTEXT = "org.springframework.test.context.TestContext";
    private static final String CONFIGURATION = "org.springframework.test.context.MergedContextConfiguration";
    private static final String CONTEXT = "org.springframework.context.ConfigurableApplicationContext";

    private static final ObservedClasses LOADS = new ObservedClasses();
    private static final ObservedClasses RESTARTS = new ObservedClasses();

    static volatile ContextLoads current = new ContextLoads(TestGateRecorder.current());

    private enum Kind { MISS, HIT, SWITCH, IGNORED }

    /** @param window id of the window that this call opened, or null */
    private record Call(Kind kind, Object key, String window, List<Object> activeBefore) {

        private static final Call IGNORED = new Call(Kind.IGNORED, null, null, null);
    }

    private final BootRecorder recorder;
    /** The open calls of a thread, innermost first. */
    private final ThreadLocal<Deque<Call>> calls = ThreadLocal.withInitial(ArrayDeque::new);
    private final Map<Object, String> ids = new HashMap<>();
    private final Set<Object> booted = new HashSet<>();
    /** Keys of the loads that have missed the cache and have not finished, in all threads. */
    private final List<Object> openMisses = new ArrayList<>();
    private final List<WeakReference<Object>> contexts = new ArrayList<>();

    ContextLoads(BootRecorder recorder) {
        this.recorder = recorder;
    }

    /** The next class of this name and loader has calls in its {@code loadContext}. */
    static void loadObserved(ClassLoader loader, String className) {
        LOADS.add(loader, className);
    }

    /** The next class of this name and loader has calls in its {@code restart}. */
    static void restartObserved(ClassLoader loader, String className) {
        RESTARTS.add(loader, className);
    }

    /** {@code loadContext} of a delegate, or of a context loader, begins. */
    public static void loadStarted(Object delegate, Object key) {
        ContextLoads loads = current;
        loads.push(() -> loads.startLoad(delegate, key));
    }

    /** @param context the result, or null if the load failed */
    public static void loadFinished(Object context) {
        ContextLoads loads = current;
        loads.pop(call -> loads.finishLoad(call, context));
    }

    /** {@code pause} or {@code restart} of a context begins. */
    public static void switchStarted() {
        ContextLoads loads = current;
        loads.push(loads::startSwitch);
    }

    public static void switchFinished() {
        current.pop(call -> { });
    }

    /** A {@code TestContextManager} was created, and with it the delegate that will load its context. */
    public static void managerCreated(Object manager) {
        current.checkManager(manager);
    }

    void checkManager(Object manager) {
        if (!recorder.enabled()) {
            return;
        }
        try {
            requireObservedDelegate(manager);
            requireNoGeneratedContexts(manager.getClass().getClassLoader());
        } catch (Throwable e) {
            recorder.uncertain("Internal error at the creation of a test context: " + e);
        }
    }

    /**
     * Looks at the delegate that this test uses. That another one was observed, or another class of the same name, says
     * nothing about it. The fields are read because the getters of a custom test context may do anything.
     */
    private void requireObservedDelegate(Object manager) throws ReflectiveOperationException {
        List<Object> delegates = new ArrayList<>();
        findDelegates(manager, delegates, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (delegates.isEmpty()) {
            recorder.uncertain("A test uses the Spring TestContext framework, but the delegate that loads its context "
                    + "was not found");
        }
        for (Object delegate : delegates) {
            Class<?> type = delegate.getClass();
            Class<?> configuration = Class.forName(CONFIGURATION, false, type.getClassLoader());
            Class<?> declaring = type.getMethod("loadContext", configuration).getDeclaringClass();
            if (!LOADS.contains(declaring)) {
                recorder.uncertain("Context loads of the delegate class " + declaring.getName() + " cannot be observed");
            }
        }
    }

    /** The manager has a test context, which has the delegate or, if it is a wrapper, another test context. */
    private static void findDelegates(Object holder, List<Object> delegates, Set<Object> visited)
            throws ReflectiveOperationException {
        if (!visited.add(holder)) {
            return;
        }
        for (Class<?> type = holder.getClass(); type.getClassLoader() != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(holder);
                if (value != null && isInstance(value, DELEGATE)) {
                    delegates.add(value);
                } else if (value != null && isInstance(value, TEST_CONTEXT)) {
                    findDelegates(value, delegates, visited);
                }
            }
        }
    }

    private interface Start {
        Call run() throws Exception;
    }

    private interface Finish {
        void run(Call call) throws Exception;
    }

    private void push(Start start) {
        if (!recorder.enabled()) {
            return;
        }
        Call call = Call.IGNORED;
        try {
            call = start.run();
        } catch (Throwable e) {
            recorder.uncertain("Internal error at the start of a context load: " + e);
        }
        calls.get().push(call);
        if (call.window != null) {
            recorder.bootStarted(call.window);
        }
    }

    private void pop(Finish finish) {
        if (!recorder.enabled()) {
            return;
        }
        Call call = calls.get().poll();
        if (call == null) {
            recorder.uncertain("A context load finished but never started");
            return;
        }
        if (calls.get().isEmpty()) {
            calls.remove();
        }
        try {
            finish.run(call);
        } catch (Throwable e) {
            recorder.uncertain("Internal error at the end of a context load: " + e);
        }
        if (call.window != null) {
            recorder.bootFinished(call.window);
        }
    }

    private Call startLoad(Object delegate, Object key) throws Exception {
        ClassLoader loader = delegate.getClass().getClassLoader();
        if (!isInstance(delegate, DELEGATE)) {
            return Call.IGNORED;
        }
        recorder.contextUsed();
        if (isCached(delegate, key, loader)) {
            return new Call(Kind.HIT, key, null, null);
        }
        Call call = new Call(Kind.MISS, key, id(key), outermost() ? activeContexts() : null);
        missStarted(key);
        return call;
    }

    private Call startSwitch() {
        Call outer = calls.get().peek();
        return outer == null || outer.kind != Kind.HIT ? Call.IGNORED : new Call(Kind.SWITCH, null, id(outer.key), null);
    }

    private void finishLoad(Call call, Object context) throws Exception {
        // First, because another thread can already get the context from the cache.
        boolean isNew = register(call, context);
        if (call.activeBefore != null) {
            for (Object earlier : call.activeBefore) {
                if (!isActive(earlier)) {
                    recorder.contextEvicted();
                }
            }
        }
        // A delegate that calls another one finishes twice with the same context.
        if (isNew) {
            requireObservedRestart(context);
            if (call.kind == Kind.HIT) {
                // For example dirtied by another thread just after the cache was asked.
                recorder.uncertain("A context booted although it was cached when its load began");
            }
            recorder.contextBooted();
            if (!firstBoot(call.key)) {
                recorder.contextRebooted();
            }
        }
    }

    private boolean outermost() {
        return calls.get().stream().noneMatch(call -> call.kind == Kind.MISS);
    }

    /** A delegate without a cache cannot answer; then every load counts as a boot. */
    private static boolean isCached(Object delegate, Object key, ClassLoader loader) throws ReflectiveOperationException {
        try {
            return (boolean) Class.forName(DELEGATE, false, loader)
                    .getMethod("isContextLoaded", Class.forName(CONFIGURATION, false, loader)).invoke(delegate, key);
        } catch (InvocationTargetException e) {
            return false;
        }
    }

    private void requireNoGeneratedContexts(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> detector;
        try {
            detector = Class.forName("org.springframework.aot.AotDetector", false, loader);
        } catch (ClassNotFoundException e) {
            return;
        }
        if ((boolean) detector.getMethod("useGeneratedArtifacts").invoke(null)) {
            recorder.uncertain("Spring AOT mode is not supported: contexts come from generated code");
        }
    }

    /** Spring restarts a paused context during a hit. Without a bracket around that, it would look like test code. */
    private void requireObservedRestart(Object context) {
        if (!isInstance(context, CONTEXT)) {
            return;
        }
        try {
            Class<?> declaring = context.getClass().getMethod("restart").getDeclaringClass();
            if (!RESTARTS.contains(declaring)) {
                recorder.uncertain("Restarts of the application context class " + declaring.getName()
                        + " cannot be observed");
            }
        } catch (NoSuchMethodException e) {
            // This version of Spring does not pause contexts.
        }
    }

    private synchronized String id(Object key) {
        return ids.computeIfAbsent(key, k -> "context-" + (ids.size() + 1));
    }

    private synchronized boolean firstBoot(Object key) {
        return booted.add(key);
    }

    private synchronized void missStarted(Object key) {
        openMisses.add(key);
    }

    /** Whether this load is the one that brought a new context. */
    private synchronized boolean register(Call call, Object context) {
        boolean loadedByOther = call.kind == Kind.HIT && openMisses.contains(call.key);
        if (call.kind == Kind.MISS) {
            openMisses.remove(call.key);
        }
        if (context == null || call.kind == Kind.IGNORED) {
            return false;
        }
        contexts.removeIf(known -> known.get() == null);
        for (WeakReference<Object> known : contexts) {
            if (known.get() == context) {
                return false;
            }
        }
        if (loadedByOther) {
            // The context is in the cache, but the thread that loaded it has not come here yet.
            return false;
        }
        contexts.add(new WeakReference<>(context));
        return true;
    }

    private synchronized List<Object> activeContexts() throws ReflectiveOperationException {
        List<Object> result = new ArrayList<>();
        for (WeakReference<Object> known : contexts) {
            Object context = known.get();
            if (context != null && isActive(context)) {
                result.add(context);
            }
        }
        return result;
    }

    private static boolean isActive(Object context) throws ReflectiveOperationException {
        return !isInstance(context, CONTEXT)
                || (boolean) Class.forName(CONTEXT, false, context.getClass().getClassLoader())
                        .getMethod("isActive").invoke(context);
    }

    private static boolean isInstance(Object object, String type) {
        try {
            return Class.forName(type, false, object.getClass().getClassLoader()).isInstance(object);
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
