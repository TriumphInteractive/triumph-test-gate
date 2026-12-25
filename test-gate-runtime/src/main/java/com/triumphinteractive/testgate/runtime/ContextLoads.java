package com.triumphinteractive.testgate.runtime;

import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

/**
 * Receives the calls that {@link ContextLoadTransformer} puts into the operations of {@link Operation}, and those that
 * {@link ProjectClassTransformer} puts around the callbacks of the project. Public only because the callers are the
 * observed classes. It calls no method of the application; what it asks, it asks Spring.
 *
 * <p><b>Boot windows.</b> The delegate of Spring asks its context cache for the context, and the answer says whether
 * the load is a hit: the recorder asks nobody. A load that misses is a window from that answer to its end: that includes
 * evictions, parent contexts, and what Spring Boot runs after the refresh. A hit runs application code only if it pauses
 * unused contexts or restarts paused ones, so only that is a window, and a thread that works in the background of a
 * test is not disturbed by ordinary hits. A delegate that does not ask a context cache of Spring in its
 * {@code loadContext} says nothing, so each of its loads is a window from the start. Pausing or closing outside of a
 * load, for example because of {@code @DirtiesContext}, belongs to the running test.
 *
 * <p><b>Keep windows.</b> The result of project code that a framework may keep beyond the test class belongs to the boot
 * set, with everything that it calls: later users get the result and enter none of the methods that made it. So each
 * operation that keeps something is a window, on whatever thread, and the recorder adds its hits to the boot set. A
 * container, which is a bean factory, an application context, or a Spring Boot application, keeps what it makes; a
 * container that is destroyed before a test class ends cannot have served a later one. Nothing says when another object
 * of a framework ends, so what it keeps is kept.
 */
public final class ContextLoads {

    private static final String DELEGATE = "org.springframework.test.context.CacheAwareContextLoaderDelegate";
    private static final String TEST_CONTEXT = "org.springframework.test.context.TestContext";
    private static final String CONFIGURATION = "org.springframework.test.context.MergedContextConfiguration";
    private static final String CONTEXT = "org.springframework.context.ConfigurableApplicationContext";
    /** Ends with the request, and the request with the test at the latest. */
    private static final String REQUEST_SCOPE = "org.springframework.web.context.request.RequestScope";
    private static final String EVICTION = "org.springframework.cache.interceptor.CacheEvictOperation";

    private static final Map<Operation, ObservedClasses> OBSERVED = new EnumMap<>(Operation.class);
    /** Whether a class is a subtype of the type with a name. Other classes have methods with the same signature. */
    private static final Map<String, ClassValue<Boolean>> SUBTYPES = new ConcurrentHashMap<>();

    static {
        for (Operation operation : Operation.values()) {
            OBSERVED.put(operation, new ObservedClasses());
        }
    }

    static volatile ContextLoads current = new ContextLoads(TestGateRecorder.current());

    private enum Kind {
        /** A load whose delegate has not heard from its context cache yet. */
        LOADING,
        MISS, HIT, SWITCH, KEEP, OBJECT,
        /** Not a window, but it becomes one if the method asks project code for something that it keeps. */
        PENDING,
        /** The cache aspect runs for a method, and has not said yet what it does to its caches. */
        CACHED,
        /** The cache aspect runs for a method, and Spring has said that it keeps no result of it. */
        UNCACHED,
        /** Inside of a window of the same thread that puts everything into the boot set already. */
        NESTED,
        IGNORED
    }

    /** @param window id of the context or of the container whose window this call opened, or null */
    private record Call(Kind kind, Object key, String window, List<Object> activeBefore) {

        private static final Call IGNORED = new Call(Kind.IGNORED, null, null, null);
        private static final Call UNCACHED = new Call(Kind.UNCACHED, null, null, null);
        private static final Call CACHED = new Call(Kind.CACHED, null, null, null);
        private static final Call NESTED = new Call(Kind.NESTED, null, null, null);
        private static final Call PENDING = new Call(Kind.PENDING, null, null, null);
        /** The window of an object that nothing sees end, and that of a callback. They are the same for every call. */
        private static final Call KEPT = new Call(Kind.KEEP, null, BootRecorder.KEPT, null);
        private static final Call CALLBACK = new Call(Kind.KEEP, null, BootRecorder.CALLBACKS, null);

        private boolean keeps() {
            return kind == Kind.KEEP || kind == Kind.OBJECT;
        }
    }

    private final BootRecorder recorder;
    /** The open calls of a thread, innermost first, and how many of them are windows without a container. */
    private static final class Open {

        private final Deque<Call> calls = new ArrayDeque<>();
        private int kept;
        private int callbacks;

        /** The window of an object, unless the thread is in one already. */
        private Call kept() {
            return kept > 0 ? Call.NESTED : Call.KEPT;
        }
    }

    /** Stays with its thread, so that a window in a loop creates no object. */
    private final ThreadLocal<Open> open = ThreadLocal.withInitial(Open::new);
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

    /** The next class of this name and loader has the calls of the operation. */
    static void observed(Operation operation, ClassLoader loader, String className) {
        OBSERVED.get(operation).add(loader, className);
    }

    /**
     * {@code loadContext} of a delegate, or of a context loader, begins.
     *
     * @param asksCache whether the method asks a context cache of Spring, so that {@link #cacheAnswered} will follow
     */
    public static void loadStarted(Object delegate, Object key, boolean asksCache) {
        ContextLoads loads = current;
        loads.push(() -> loads.startLoad(delegate, key, asksCache));
    }

    /** The context cache has answered the delegate that asked it in its {@code loadContext}: a context, or null. */
    public static void cacheAnswered(Object context) {
        ContextLoads loads = current;
        loads.replace(Kind.LOADING,
                loading -> context == null ? loads.miss(loading.key) : new Call(Kind.HIT, loading.key, null, null));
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
     * in the meantime is rare and short, so it is not told apart. Or a bean factory finds out what a factory bean makes,
     * or a Spring Boot application begins to run.
     */
    public static void keepStarted(Object container) {
        ContextLoads loads = current;
        loads.push(() -> loads.startKeep(Kind.KEEP, container));
    }

    /**
     * The same for a method whose signature other classes have too: a container of the named type keeps something, any
     * other object is ignored.
     */
    public static void keepStartedIf(Object container, String type) {
        ContextLoads loads = current;
        loads.push(() -> isA(container, type) ? loads.startKeep(Kind.KEEP, container) : Call.IGNORED);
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
            current.replace(Kind.OBJECT, object -> Call.IGNORED);
        }
    }

    /** An object of a framework, which nothing sees end, begins to make something that it keeps. */
    public static void keptStarted() {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            Open thread = loads.open.get();
            loads.enter(thread, thread.kept());
        }
    }

    /** A method begins that keeps something only if it gets as far as {@link #scopeAsked} or {@link #choiceMade}. */
    public static void pendingStarted(Object owner) {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            loads.enter(loads.open.get(), new Call(Kind.PENDING, owner, null, null));
        }
    }

    /** The same for a method that needs no container: it keeps something only if it gets as far as {@link #choiceMade}. */
    public static void choicePending() {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            loads.enter(loads.open.get(), Call.PENDING);
        }
    }

    /**
     * A bean factory asks a scope for a bean. The scope keeps it for as long as it likes, and the bean factory that has
     * the scope is the container.
     */
    public static void scopeAsked(Object scope) {
        ContextLoads loads = current;
        if (scope == null || !scope.getClass().getName().equals(REQUEST_SCOPE)) {
            // Without a container, whatever asked keeps the bean.
            loads.replace(Kind.PENDING, pending -> pending.key == null ? loads.open.get().kept()
                    : loads.startKeep(Kind.KEEP, pending.key));
        }
    }

    /** The method asks project code which of several objects to use, and remembers the answer. */
    public static void choiceMade() {
        ContextLoads loads = current;
        loads.replace(Kind.PENDING, pending -> loads.open.get().kept());
    }

    /** The cache aspect of Spring begins to handle the call of a method. Until Spring says more, it keeps the result. */
    public static void cacheStarted() {
        current.push(() -> Call.CACHED);
    }

    /**
     * Spring has found the cache operations of the method, or none. With none, or if all that the method does to a
     * cache is to evict, it keeps no result. Otherwise the rest of the call is a window: the conditions, the keys, the
     * method, the veto, and the write decide together what a later reader of the cache gets.
     */
    public static void cacheOperations(Object operations) {
        ContextLoads loads = current;
        loads.replace(Kind.CACHED, cached -> keepsResult(operations) ? loads.open.get().kept() : Call.UNCACHED);
    }

    /**
     * A part of the cache aspect begins that runs the method or follows it. In a call that keeps no result it is no
     * window. Outside of such a call it is one: a method that others call, or the rest of a call whose future came from
     * the cache and is complete now.
     */
    public static void cachePartStarted() {
        ContextLoads loads = current;
        loads.push(() -> {
            Open thread = loads.open.get();
            Call outer = thread.calls.peek();
            return outer != null && outer.kind == Kind.UNCACHED ? Call.UNCACHED : thread.kept();
        });
    }

    /** A method whose result a cache keeps has returned it. Its window ends, unless the result is a future. */
    public static void resultFinished(Object result) {
        ContextLoads loads = current;
        loads.pop(call -> {
            if (call.keeps() || call.kind == Kind.NESTED) {
                loads.follow(result);
            }
        });
    }

    /** The cache aspect has asked its handler for reactive results. A plain object says that this is none. */
    public static void reactiveResult(Object result) {
        ContextLoads loads = current;
        if (loads.recorder.enabled() && result != null && result.getClass() != Object.class) {
            loads.recorder.uncertain("The cache aspect of Spring keeps a reactive result, whose value is made after the "
                    + "method has returned: the recorder cannot follow that");
        }
    }

    /**
     * A method of the project begins that a library calls for a value, and nothing says that the library asks again
     * the next time. Inside of another one of this thread, it adds nothing.
     */
    public static void callbackStarted() {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            Open thread = loads.open.get();
            // What an object keeps is in the boot set in any case.
            loads.enter(thread, thread.callbacks > 0 || thread.kept > 0 ? Call.NESTED : Call.CALLBACK);
        }
    }

    public static void keepFinished() {
        current.pop(null);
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
            Class<?> declaring = type.getMethod(Operation.LOAD.method, configuration).getDeclaringClass();
            if (!OBSERVED.get(Operation.LOAD).contains(declaring)) {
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
                if (value != null && isA(value, DELEGATE)) {
                    delegates.add(value);
                } else if (value != null && isA(value, TEST_CONTEXT)) {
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

    private interface Change {
        Call run(Call call) throws Exception;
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
        enter(open.get(), call);
    }

    private void enter(Open thread, Call call) {
        thread.calls.push(call);
        started(thread, call);
    }

    private void started(Open thread, Call call) {
        if (call.keeps()) {
            if (call == Call.KEPT) {
                thread.kept++;
            } else if (call == Call.CALLBACK) {
                thread.callbacks++;
            }
            recorder.keepStarted(call.window);
        } else if (call.window != null) {
            recorder.bootStarted(call.window);
        }
    }

    private void finished(Open thread, Call call) {
        if (call.keeps()) {
            if (call == Call.KEPT) {
                thread.kept--;
            } else if (call == Call.CALLBACK) {
                thread.callbacks--;
            }
            recorder.keepFinished(call.window);
        } else if (call.window != null) {
            recorder.bootFinished(call.window);
        }
    }

    /** @param finish what to do before the window of the call ends, or null */
    private void pop(Finish finish) {
        if (!recorder.enabled()) {
            return;
        }
        Open thread = open.get();
        Call call = thread.calls.poll();
        if (call == null) {
            recorder.uncertain("An observed call finished but never started");
            return;
        }
        if (finish != null) {
            try {
                finish.run(call);
            } catch (Throwable e) {
                recorder.uncertain("Internal error at the end of an observed call: " + e);
            }
        }
        finished(thread, call);
    }

    /**
     * The method that this thread is in has learned something about itself. Its call is the innermost one: every call
     * that began later has ended.
     */
    private void replace(Kind expected, Change change) {
        if (!recorder.enabled()) {
            return;
        }
        Open thread = open.get();
        Call call = thread.calls.peek();
        if (call == null || call.kind != expected) {
            return;
        }
        Call next;
        try {
            next = change.run(call);
        } catch (Throwable e) {
            recorder.uncertain("Internal error inside of an observed call: " + e);
            return;
        }
        thread.calls.pop();
        finished(thread, call);
        enter(thread, next);
    }

    /**
     * The value of a future that is not complete is made after the method has returned, on whatever thread. Until it is
     * complete, a window stays open. Only a future of the JDK is asked and told anything.
     */
    private void follow(Object result) {
        if (!(result instanceof Future<?>) && !(result instanceof CompletionStage<?>)) {
            return;
        }
        if (result.getClass() == CompletableFuture.class) {
            CompletableFuture<?> future = (CompletableFuture<?>) result;
            if (!future.isDone()) {
                recorder.keepStarted(BootRecorder.KEPT);
                future.whenComplete((value, error) -> recorder.keepFinished(BootRecorder.KEPT));
            }
        } else if (!result.getClass().getName().startsWith("java.") || !(result instanceof Future<?> future)
                || !future.isDone()) {
            recorder.uncertain("A cache keeps a result of the class " + result.getClass().getName() + ", whose value "
                    + "may be made after the method has returned: the recorder cannot follow that");
        }
    }

    private Call startLoad(Object delegate, Object key, boolean asksCache) throws Exception {
        if (!isA(delegate, DELEGATE)) {
            return Call.IGNORED;
        }
        recorder.contextUsed();
        return asksCache ? new Call(Kind.LOADING, key, null, null) : miss(key);
    }

    private Call miss(Object key) throws Exception {
        Call call = new Call(Kind.MISS, key, id(key), outermost() ? activeContexts() : null);
        missStarted(key);
        return call;
    }

    /** A cache pauses and restarts contexts while it answers, and after it has answered that it has the context. */
    private Call startSwitch() {
        Call outer = open.get().calls.peek();
        return outer == null || (outer.kind != Kind.HIT && outer.kind != Kind.LOADING) ? Call.IGNORED
                : new Call(Kind.SWITCH, null, id(outer.key), null);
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
        // What a load of the TestContext framework makes is part of the context that it hands out.
        boolean handedOut = open.get().calls.stream().anyMatch(call -> call.kind == Kind.MISS);
        // Here, so that no other thread opens a window of this container first.
        recorder.containerStarted(id, handedOut);
        return new Call(kind, null, id, null);
    }

    /** A collection of the JDK is read. One of another kind may be of the application, and counts as keeping. */
    private static boolean keepsResult(Object operations) {
        if (operations == null) {
            return false;
        }
        if (!(operations instanceof Collection<?> collection) || !operations.getClass().getName().startsWith("java.")) {
            return true;
        }
        for (Object operation : collection) {
            if (operation == null || !operation.getClass().getName().equals(EVICTION)) {
                return true;
            }
        }
        return false;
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
            requireObserved(context);
            if (call.kind == Kind.HIT) {
                // Something else than a load that the recorder saw has put it into the cache.
                recorder.uncertain("A context that no observed load has made came from the context cache");
            } else if (call.kind == Kind.LOADING) {
                recorder.uncertain("A context was loaded although its delegate did not hear from the context cache");
            }
            recorder.contextBooted();
            if (!firstBoot(call.key)) {
                recorder.contextRebooted();
            }
        }
    }

    private boolean outermost() {
        return open.get().calls.stream().noneMatch(call -> call.kind == Kind.MISS);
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

    /**
     * Looks at the classes of a context that the TestContext framework has loaded, and of its bean factory. Without a
     * bracket, a restart during a hit would look like code of a test, and so would a bean that is created in a test.
     */
    private void requireObserved(Object context) throws ReflectiveOperationException {
        if (!isA(context, CONTEXT)) {
            return;
        }
        for (String name : Operation.SWITCH.names()) {
            try {
                Class<?> declaring = context.getClass().getMethod(name).getDeclaringClass();
                if (!OBSERVED.get(Operation.SWITCH).contains(declaring)) {
                    recorder.uncertain("Calls of " + name + " of the application context class " + declaring.getName()
                            + " cannot be observed");
                }
            } catch (NoSuchMethodException e) {
                // This version of Spring does not pause contexts.
            }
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
        for (Operation operation : Operation.values()) {
            if (operation.check == Operation.Check.BEAN_FACTORY && (type == null || !allObserved(type, operation))) {
                recorder.uncertain("Beans that the bean factory of the application context class "
                        + context.getClass().getName() + " creates after the start of the context cannot be observed");
                return;
            }
        }
    }

    /**
     * Whether a bean factory of this type has methods of the operation, and the classes that declare them were all
     * observed. Most of these methods are not public, their parameters differ between the versions of Spring, and a
     * method with the same name and other parameters is none of them.
     */
    private static boolean allObserved(Class<?> beanFactory, Operation operation) {
        boolean found = false;
        for (Class<?> type = beanFactory; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isAbstract(method.getModifiers())
                        && operation.matches(type.getName().replace('.', '/'), method.getName(),
                                MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                                        .toMethodDescriptorString())) {
                    if (!OBSERVED.get(operation).contains(type)) {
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
        if (!isA(context, CONTEXT) || !declaredBySpring(context.getClass().getMethod("isActive"))) {
            return true;
        }
        return (boolean) Class.forName(CONTEXT, false, context.getClass().getClassLoader())
                .getMethod("isActive").invoke(context);
    }

    private static boolean declaredBySpring(Method method) {
        return method.getDeclaringClass().getName().startsWith("org.springframework.");
    }

    private static boolean isA(Object object, String type) {
        return SUBTYPES.computeIfAbsent(type, name -> new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> candidate) {
                try {
                    return Class.forName(name, false, candidate.getClassLoader()).isAssignableFrom(candidate);
                } catch (ClassNotFoundException | LinkageError e) {
                    return false;
                }
            }
        }).get(object.getClass());
    }
}
