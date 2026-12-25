package com.triumphinteractive.testgate.runtime;

import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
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
 * Receives the calls that {@link ContextLoadTransformer} puts into the Spring TestContext framework, into bean factories,
 * and into application contexts. Public only because the callers are the observed classes. It calls no method of the
 * application; what it asks, it asks Spring.
 *
 * <p><b>Boot windows.</b> The cache itself says at the start of a load whether it is a hit. A load that misses is a
 * window from its start to its end: that includes evictions, parent contexts, and what Spring Boot runs after the
 * refresh. A hit runs application code only if it pauses unused contexts or restarts paused ones, so only that is a
 * window, and a thread that works in the background of a test is not disturbed by ordinary hits. Pausing or closing
 * outside of a load, for example because of {@code @DirtiesContext}, belongs to the running test.
 *
 * <p><b>Keep windows.</b> A container, which is a bean factory or an application context, keeps what it makes: singletons,
 * the objects of factory beans, what it learns from a factory bean about its object, and what a refresh sets up. Later
 * users get that from the container and enter none of the methods that made it. So each such step is a window, on
 * whatever thread, in whatever container, and the recorder adds its hits to the boot set. Who owns a container is not asked, with one exception that needs no guess: a container
 * that is destroyed before a test class ends cannot have served a later one.
 */
public final class ContextLoads {

    private static final String DELEGATE = "org.springframework.test.context.CacheAwareContextLoaderDelegate";
    private static final String TEST_CONTEXT = "org.springframework.test.context.TestContext";
    private static final String CONFIGURATION = "org.springframework.test.context.MergedContextConfiguration";
    private static final String CONTEXT = "org.springframework.context.ConfigurableApplicationContext";
    private static final String OBJECT_FACTORY = "org.springframework.beans.factory.ObjectFactory";
    private static final String BEAN_FACTORY = "org.springframework.beans.factory.BeanFactory";

    private static final ObservedClasses LOADS = new ObservedClasses();
    private static final ObservedClasses SWITCHES = new ObservedClasses();
    private static final ObservedClasses CREATIONS = new ObservedClasses();
    /** Other classes than contexts have a method with the name and the descriptor of {@code refresh}. */
    private static final ClassValue<Boolean> IS_CONTEXT = subtypesOf(CONTEXT);
    /** The same for the questions about the scope of a bean. */
    private static final ClassValue<Boolean> IS_BEAN_FACTORY = subtypesOf(BEAN_FACTORY);

    static volatile ContextLoads current = new ContextLoads(TestGateRecorder.current());

    private enum Kind { MISS, HIT, SWITCH, KEEP, OBJECT, IGNORED }

    /** @param window id of the context or of the container whose window this call opened, or null */
    private record Call(Kind kind, Object key, String window, List<Object> activeBefore) {

        private static final Call IGNORED = new Call(Kind.IGNORED, null, null, null);

        private boolean keeps() {
            return kind == Kind.KEEP || kind == Kind.OBJECT;
        }
    }

    private final BootRecorder recorder;
    /** The open calls of a thread, innermost first. */
    private final ThreadLocal<Deque<Call>> calls = ThreadLocal.withInitial(ArrayDeque::new);
    private final Map<Object, String> ids = new HashMap<>();
    private final Set<Object> booted = new HashSet<>();
    /** Keys of the loads that have missed the cache and have not finished, in all threads. */
    private final List<Object> openMisses = new ArrayList<>();
    private final List<WeakReference<Object>> contexts = new ArrayList<>();
    /** The containers that have made something and have not been destroyed since. */
    private final List<Container> containers = new ArrayList<>();
    private int containerCount;

    private record Container(WeakReference<Object> object, String id) {
    }

    ContextLoads(BootRecorder recorder) {
        this.recorder = recorder;
    }

    /** The next class of this name and loader has calls in its {@code loadContext}. */
    static void loadObserved(ClassLoader loader, String className) {
        LOADS.add(loader, className);
    }

    /** The next class of this name and loader has calls in its {@code restart} or its {@code pause}. */
    static void switchObserved(ClassLoader loader, String className) {
        SWITCHES.add(loader, className);
    }

    /** The next class of this name and loader has calls in a method that creates singletons or objects of factory beans. */
    static void creationObserved(ClassLoader loader, String className) {
        CREATIONS.add(loader, className);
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

    /**
     * A bean factory begins to create a singleton, or waits for another thread that does. A call that finds the singleton
     * in the meantime is rare and short, so it is not told apart. Or a Spring Boot application begins to run.
     */
    public static void keepStarted(Object container) {
        ContextLoads loads = current;
        loads.push(() -> loads.startKeep(Kind.KEEP, container));
    }

    /**
     * A Spring Boot application has started, or has failed to. Nothing says when an application ends, but its context
     * does.
     *
     * @param context the result, or null if the start failed
     */
    public static void runFinished(Object context) {
        ContextLoads loads = current;
        loads.pop(call -> loads.finishRun(call, context));
    }

    /** A bean factory begins to get the object of a factory bean. Whether it keeps the object is not known yet. */
    public static void objectStarted(Object beanFactory) {
        ContextLoads loads = current;
        loads.push(() -> loads.startKeep(Kind.OBJECT, beanFactory));
    }

    /**
     * Spring got an answer inside of the method that {@link #objectStarted} announced: whether the factory bean is a
     * singleton, or whether the bean factory has the factory bean as a singleton. After a no, it does not keep the object.
     */
    public static void objectKept(boolean kept) {
        if (!kept) {
            current.endObject();
        }
    }

    /**
     * {@code isSingleton} or {@code isPrototype} begins, of a bean factory or of something else. A bean factory asks a
     * factory bean for the answer, creates it for that if it has to, and remembers which beans of a type are singletons.
     */
    public static void questionStarted(Object beanFactory) {
        ContextLoads loads = current;
        loads.push(() -> IS_BEAN_FACTORY.get(beanFactory.getClass()) ? loads.startKeep(Kind.KEEP, beanFactory) : Call.IGNORED);
    }

    /** {@code refresh} begins, of a context or of something else. */
    public static void refreshStarted(Object context) {
        ContextLoads loads = current;
        loads.push(() -> IS_CONTEXT.get(context.getClass()) ? loads.startKeep(Kind.KEEP, context) : Call.IGNORED);
    }

    public static void keepFinished() {
        current.pop(call -> { });
    }

    /** A bean factory has destroyed its singletons, or a context its beans. */
    public static void destroyed(Object container) {
        current.forget(container);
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

    private static ClassValue<Boolean> subtypesOf(String name) {
        return new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> type) {
                try {
                    return Class.forName(name, false, type.getClassLoader()).isAssignableFrom(type);
                } catch (ClassNotFoundException | LinkageError e) {
                    return false;
                }
            }
        };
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
            recorder.uncertain("Internal error at the start of an observed call: " + e);
        }
        calls.get().push(call);
        if (call.keeps()) {
            recorder.keepStarted(call.window);
        } else if (call.window != null) {
            recorder.bootStarted(call.window);
        }
    }

    private void pop(Finish finish) {
        if (!recorder.enabled()) {
            return;
        }
        Call call = calls.get().poll();
        if (call == null) {
            recorder.uncertain("An observed call finished but never started");
            return;
        }
        if (calls.get().isEmpty()) {
            calls.remove();
        }
        try {
            finish.run(call);
        } catch (Throwable e) {
            recorder.uncertain("Internal error at the end of an observed call: " + e);
        }
        if (call.keeps()) {
            recorder.keepFinished(call.window);
        } else if (call.window != null) {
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

    private synchronized Call startKeep(Kind kind, Object container) {
        containers.removeIf(known -> known.object.get() == null);
        for (Container known : containers) {
            if (known.object.get() == container) {
                return new Call(kind, null, known.id, null);
            }
        }
        String id = "container-" + ++containerCount;
        containers.add(new Container(new WeakReference<>(container), id));
        // Here, so that no other thread opens a window of this container first.
        recorder.containerStarted(id);
        return new Call(kind, null, id, null);
    }

    private void endObject() {
        if (!recorder.enabled()) {
            return;
        }
        Deque<Call> open = calls.get();
        Call call = open.peek();
        if (call != null && call.kind == Kind.OBJECT) {
            open.pop();
            open.push(Call.IGNORED);
            recorder.keepFinished(call.window);
        }
    }

    private void finishRun(Call call, Object context) {
        if (!call.keeps()) {
            return;
        }
        String follows = null;
        synchronized (this) {
            // A second run of the same application is another container.
            containers.removeIf(known -> known.id.equals(call.window));
            for (Container known : containers) {
                if (context != null && known.object.get() == context) {
                    follows = known.id;
                }
            }
        }
        recorder.containerFollows(call.window, follows);
    }

    private void forget(Object container) {
        if (!recorder.enabled()) {
            return;
        }
        String id = null;
        synchronized (this) {
            for (Container known : containers) {
                if (known.object.get() == container) {
                    id = known.id;
                }
            }
            containers.removeIf(known -> known.object.get() == container);
        }
        if (id != null) {
            recorder.containerDestroyed(id);
        }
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
            requireObservedSwitches(context);
            requireObservedCreations(context);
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

    /**
     * A delegate without a cache cannot answer; then every load counts as a boot. So does every load of a delegate that
     * answers with a method of the application, which is not asked.
     */
    private static boolean isCached(Object delegate, Object key, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> configuration = Class.forName(CONFIGURATION, false, loader);
        if (!declaredBySpring(delegate.getClass().getMethod("isContextLoaded", configuration))) {
            return false;
        }
        try {
            return (boolean) Class.forName(DELEGATE, false, loader).getMethod("isContextLoaded", configuration)
                    .invoke(delegate, key);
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

    /** Spring pauses and restarts contexts during a hit. Without a bracket around that, it would look like test code. */
    private void requireObservedSwitches(Object context) {
        if (!isInstance(context, CONTEXT)) {
            return;
        }
        for (String name : List.of("restart", "pause")) {
            try {
                Class<?> declaring = context.getClass().getMethod(name).getDeclaringClass();
                if (!SWITCHES.contains(declaring)) {
                    recorder.uncertain("Calls of " + name + " of the application context class " + declaring.getName()
                            + " cannot be observed");
                }
            } catch (NoSuchMethodException e) {
                // This version of Spring does not pause contexts.
            }
        }
    }

    /** Without brackets in the bean factory of a context, a bean that it creates in a test would look like code of that test. */
    private void requireObservedCreations(Object context) throws ReflectiveOperationException {
        if (!isInstance(context, CONTEXT)) {
            return;
        }
        ClassLoader loader = context.getClass().getClassLoader();
        Method getter = Class.forName(CONTEXT, false, loader).getMethod("getBeanFactory");
        Class<?> type = null;
        // Both base classes of Spring have a final method for this. Another one could do anything.
        if (declaredBySpring(context.getClass().getMethod("getBeanFactory"))) {
            try {
                type = getter.invoke(context).getClass();
            } catch (InvocationTargetException e) {
                // Closed already, so it creates nothing any more.
                return;
            }
        }
        boolean observed = false;
        if (type != null) {
            try {
                observed = CREATIONS.contains(type.getMethod("getSingleton", String.class,
                        Class.forName(OBJECT_FACTORY, false, loader)).getDeclaringClass())
                        && CREATIONS.contains(type.getMethod("isSingleton", String.class).getDeclaringClass())
                        && CREATIONS.contains(type.getMethod("isPrototype", String.class).getDeclaringClass())
                        && allObserved(type, ContextLoadTransformer::asksFactoryBean)
                        && allObserved(type, ContextLoadTransformer::asksTypeOfObject);
            } catch (NoSuchMethodException e) {
                // Not a bean factory of Spring.
            }
        }
        if (!observed) {
            recorder.uncertain("Beans that the bean factory of the application context class "
                    + context.getClass().getName() + " creates after the start of the context cannot be observed");
        }
    }

    private interface Signature {
        boolean matches(String name, String descriptor);
    }

    /**
     * Whether a bean factory of this type has methods with such a signature, and the classes that declare them were all
     * observed. These methods are not public, their parameters differ between the versions of Spring, and a method with
     * the same name and other parameters is none of them.
     */
    private static boolean allObserved(Class<?> beanFactory, Signature signature) {
        boolean found = false;
        for (Class<?> type = beanFactory; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isAbstract(method.getModifiers())
                        && signature.matches(method.getName(), MethodType.methodType(method.getReturnType(),
                                method.getParameterTypes()).toMethodDescriptorString())) {
                    if (!CREATIONS.contains(type)) {
                        return false;
                    }
                    found = true;
                }
            }
        }
        return found;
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

    /** Only for the statistics. A context with a method of its own for this is not asked and counts as active. */
    private static boolean isActive(Object context) throws ReflectiveOperationException {
        if (!isInstance(context, CONTEXT) || !declaredBySpring(context.getClass().getMethod("isActive"))) {
            return true;
        }
        return (boolean) Class.forName(CONTEXT, false, context.getClass().getClassLoader())
                .getMethod("isActive").invoke(context);
    }

    private static boolean declaredBySpring(Method method) {
        return method.getDeclaringClass().getName().startsWith("org.springframework.");
    }

    private static boolean isInstance(Object object, String type) {
        try {
            return Class.forName(type, false, object.getClass().getClassLoader()).isInstance(object);
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
