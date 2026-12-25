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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Receives the calls that {@link ContextLoadTransformer} puts into the operations of {@link Operation}, and those that
 * {@link ProjectClassTransformer} puts around the callbacks of the project. Public only because the callers are the
 * observed classes.
 *
 * <p>It calls no method of an object of the application, also not {@code equals}, {@code hashCode}, or
 * {@code toString}: such objects are compared by identity and named by their class. What it asks, it asks the JVM, a
 * future of the JDK, and methods that Spring declares: whether a context is active, which bean factory it has, and
 * whether contexts come from generated code. The one class loader that it asks is the one of the TestContext framework,
 * for the class that answers the last question.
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
 *
 * <p><b>Results.</b> A window ends when its method returns. The value of a future that is not complete then is made
 * later, by code that the window does not see. So what a window returns goes through one place, {@link #returned}: for
 * callbacks, for objects, and for containers alike.
 *
 * <p><b>Concurrency.</b> The stack of open calls ({@link #open}) is thread-local. Shared tables ({@link #booted},
 * {@link #contexts}, {@link #unexplained}, {@link #containers}) are guarded by this instance's lock, which may be held
 * when calling {@link BootRecorder#containerStarted} and is never held during calls to Spring or to a future's
 * {@code whenComplete} action.
 */
public final class ContextLoads {

    private static final String DELEGATE = "org.springframework.test.context.CacheAwareContextLoaderDelegate";
    private static final String TEST_CONTEXT = "org.springframework.test.context.TestContext";
    private static final String CONTEXT = "org.springframework.context.ConfigurableApplicationContext";
    /** Ends with the request, and the request with the test at the latest. */
    private static final String REQUEST_SCOPE = "org.springframework.web.context.request.RequestScope";
    private static final String EVICTION = "org.springframework.cache.interceptor.CacheEvictOperation";

    private static final Map<Operation, ObservedClasses> OBSERVED = new EnumMap<>(Operation.class);
    /** The type with a name that a class has, or none. Other classes have methods with the same signature. */
    private static final Map<String, ClassValue<List<Class<?>>>> SUPERTYPES = new ConcurrentHashMap<>();

    static {
        for (Operation operation : Operation.values()) {
            OBSERVED.put(operation, new ObservedClasses());
        }
    }

    static volatile ContextLoads current = new ContextLoads(TestGateRecorder.current());

    private enum Kind {
        /** A load whose delegate has not heard from its context cache yet. */
        LOADING,
        MISS, HIT, SWITCH,
        /** A container makes something. */
        KEEP,
        /** A bean factory gets the object of a factory bean, and has not said that it does not keep it. */
        OBJECT,
        /** An object that nothing sees end makes something. */
        KEPT,
        /** A method of the project runs that a library calls for a value. */
        CALLBACK,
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

    /** An observed call that has begun and has not ended. Never compared: its key is an object of somebody else. */
    private static final class Call {

        private static final Call IGNORED = new Call(Kind.IGNORED, null, null, null);
        private static final Call UNCACHED = new Call(Kind.UNCACHED, null, null, null);
        private static final Call NESTED = new Call(Kind.NESTED, null, null, null);
        private static final Call PENDING = new Call(Kind.PENDING, null, null, null);
        /** The window of an object that nothing sees end, and that of a callback. They are the same for every call. */
        private static final Call KEPT = new Call(Kind.KEPT, null, BootRecorder.KEPT, null);
        private static final Call CALLBACK = new Call(Kind.CALLBACK, null, BootRecorder.CALLBACKS, null);

        private final Kind kind;
        /**
         * The configuration of a load, the owner of a pending call, the method that the cache aspect handles, as the
         * JDK describes it, or the name of the bean that a container makes.
         */
        private final Object key;
        /** The id of the window that this call opened, or null. */
        private final String window;
        private final List<Object> activeBefore;

        private Call(Kind kind, Object key, String window, List<Object> activeBefore) {
            this.kind = kind;
            this.key = key;
            this.window = window;
            this.activeBefore = activeBefore;
        }

        private boolean keeps() {
            return kind == Kind.KEEP || kind == Kind.OBJECT || kind == Kind.KEPT || kind == Kind.CALLBACK;
        }
    }

    private final BootRecorder recorder;
    /** Names the window of a load by its configuration, or null: then the windows are counted. */
    private final Function<Object, String> windowNames;

    /** The open calls of a thread, innermost first, and how many of them are windows without a container. */
    private static final class Open {

        private final Deque<Call> calls = new ArrayDeque<>();
        private int kept;
        private int callbacks;

        /**
         * The window of an object, unless the thread is in one already.
         *
         * @param method the method that the cache aspect handles, or null
         */
        private Call kept(Object method) {
            if (method == null) {
                return kept > 0 ? Call.NESTED : Call.KEPT;
            }
            return kept > 0 ? new Call(Kind.NESTED, method, null, null)
                    : new Call(Kind.KEPT, method, BootRecorder.KEPT, null);
        }
    }

    /** Stays with its thread, so that a window in a loop creates no object. */
    private final ThreadLocal<Open> open = ThreadLocal.withInitial(Open::new);
    /** The configurations that have booted a context. */
    private final List<WeakReference<Object>> booted = new ArrayList<>();
    /** The loads that have missed the cache and have not finished, in all threads. */
    private int openMisses;
    private final List<WeakReference<Object>> contexts = new ArrayList<>();
    /** Contexts that came from the cache while a load ran that may have made them. */
    private final List<WeakReference<Object>> unexplained = new ArrayList<>();
    /** The containers that have made something and have not been destroyed since. */
    private final List<Container> containers = new ArrayList<>();
    private int containerCount;
    private int windowCount;

    private record Container(WeakReference<Object> object, String id) {
    }

    ContextLoads(BootRecorder recorder) {
        this(recorder, null);
    }

    /**
     * @param windowNames names the window of a load by its configuration, for a test that tells its own configurations
     *                    apart; null to count the windows, because only the application could say which of its
     *                    configurations are equal
     */
    ContextLoads(BootRecorder recorder, Function<Object, String> windowNames) {
        this.recorder = recorder;
        this.windowNames = windowNames;
    }

    /** The next class of this name and loader has the calls of the operation. */
    static void observed(Operation operation, ClassLoader loader, String className) {
        OBSERVED.get(operation).add(loader, className);
    }

    /**
     * {@code loadContext} of a delegate, or of a context loader, begins.
     *
     * @param asksCache whether the method asks a context cache of Spring, so that {@link #cacheAnswered} will follow
     * @param where     the row and the method that call, here and in all that follow
     */
    public static void loadStarted(Object delegate, Object key, boolean asksCache, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.startLoad(delegate, key, asksCache));
    }

    /** The context cache has answered the delegate that asked it in its {@code loadContext}: a context, or null. */
    public static void cacheAnswered(Object context) {
        ContextLoads loads = current;
        loads.replace(Kind.LOADING,
                loading -> context == null ? loads.miss(loading.key) : new Call(Kind.HIT, loading.key, null, null));
    }

    /** @param context the result, or null if the load failed */
    public static void loadFinished(Object context, String where) {
        ContextLoads loads = current;
        loads.pop(where, call -> loads.finishLoad(call, context));
    }

    /** {@code pause} or {@code restart} of a context begins. */
    public static void switchStarted(String where) {
        ContextLoads loads = current;
        loads.push(where, loads::startSwitch);
    }

    public static void switchFinished(String where) {
        current.pop(where, null);
    }

    /**
     * A bean factory begins to create a singleton, or waits for another thread that does. A call that finds the singleton
     * in the meantime is rare and short, so it is not told apart.
     *
     * @param name the name of the bean, for the messages
     */
    public static void singletonStarted(Object container, Object name, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.startKeep(Kind.KEEP, container, name instanceof String ? name : null));
    }

    /**
     * A bean factory finds out what a factory bean makes, or shows a definition to its post processors, or a Spring
     * Boot application begins to run.
     */
    public static void keepStarted(Object container, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.startKeep(Kind.KEEP, container, null));
    }

    /**
     * The same for a method whose signature other classes have too: a container of the named type keeps something, any
     * other object is ignored.
     */
    public static void keepStartedIf(Object container, String type, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> isA(container, type) ? loads.startKeep(Kind.KEEP, container, null) : Call.IGNORED);
    }

    /**
     * A Spring Boot application has started, or has failed to. Nothing says when an application ends, but its context
     * does.
     *
     * @param context the result, or null if the start failed
     */
    public static void runFinished(Object context, String where) {
        ContextLoads loads = current;
        loads.pop(where, call -> loads.finishRun(call, context));
    }

    /** A bean factory begins to get the object of a factory bean. Whether it keeps the object is not known yet. */
    public static void objectStarted(Object beanFactory, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.startKeep(Kind.OBJECT, beanFactory, null));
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
    public static void keptStarted(String where) {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            Open thread = loads.open.get();
            loads.enter(thread, thread.kept(null));
        }
    }

    /** A method begins that keeps something only if it gets as far as {@link #scopeAsked} or {@link #choiceMade}. */
    public static void pendingStarted(Object owner, String where) {
        ContextLoads loads = current;
        if (loads.recorder.enabled()) {
            loads.enter(loads.open.get(), new Call(Kind.PENDING, owner, null, null));
        }
    }

    /** The same for a method that needs no container: it keeps something only if it gets as far as {@link #choiceMade}. */
    public static void choicePending(String where) {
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
            loads.replace(Kind.PENDING, pending -> pending.key == null ? loads.open.get().kept(null)
                    : loads.startKeep(Kind.KEEP, pending.key, null));
        }
    }

    /** The method asks project code which of several objects to use, and remembers the answer. */
    public static void choiceMade() {
        ContextLoads loads = current;
        loads.replace(Kind.PENDING, pending -> loads.open.get().kept(null));
    }

    /**
     * The cache aspect of Spring begins to handle the call of a method. Until Spring says more, it keeps the result.
     *
     * @param method the method, as the JDK describes it
     */
    public static void cacheStarted(Object method, String where) {
        current.push(where, () -> new Call(Kind.CACHED, method, null, null));
    }

    /**
     * Spring has found the cache operations of the method, or none. With none, or if all that the method does to a
     * cache is to evict, it keeps no result. Otherwise the rest of the call is a window: the conditions, the keys, the
     * method, the veto, and the write decide together what a later reader of the cache gets.
     */
    public static void cacheOperations(Object operations) {
        ContextLoads loads = current;
        loads.replace(Kind.CACHED,
                cached -> keepsResult(operations) ? loads.open.get().kept(cached.key) : Call.UNCACHED);
    }

    /**
     * The cache aspect begins to run the method. In a call that keeps no result this is no window. Outside of such a
     * call it is one: a method that others call, or a call that a cache makes when it has no entry.
     */
    public static void cachePartStarted(String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.cachePart(null));
    }

    /**
     * The cache aspect goes on after the lookup. In a call that keeps no result this is no window. Outside of such a
     * call it is one: the rest of a call whose future came from the cache and is complete now.
     */
    public static void cacheEvaluationStarted(Object method, String where) {
        ContextLoads loads = current;
        loads.push(where, () -> loads.cachePart(method));
    }

    /** A window whose method returns nothing that could get its value later has ended. */
    public static void keepFinished(String where) {
        current.pop(where, null);
    }

    /**
     * A window has ended.
     *
     * @param result what its method returned, or null if it threw or returns no object
     */
    public static void keepFinished(Object result, String where) {
        current.finish(result, where, false);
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

    /** A callback has ended, and it threw or returns no object. */
    public static void callbackFinished() {
        current.finish(null, null, true);
    }

    /** @param method the class and the name of the callback */
    public static void callbackReturned(Object result, String method) {
        current.finish(result, method, true);
    }

    /** A bean factory has destroyed its singletons, or a context its beans. */
    public static void destroyed(Object container, String where) {
        current.forget(container);
    }

    /** A {@code TestContextManager} was created, and with it the delegate that will load its context. */
    public static void managerCreated(Object manager, String where) {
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
            recorder.uncertain("Internal error at the creation of a test context: " + Failures.text(e));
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
            Class<?> declaring = null;
            for (Method declared : supertype(type, DELEGATE).getDeclaredMethods()) {
                if (declared.getName().equals(Operation.LOAD.method) && declared.getParameterCount() == 1) {
                    declaring = type.getMethod(Operation.LOAD.method, declared.getParameterTypes()).getDeclaringClass();
                }
            }
            if (declaring == null || !OBSERVED.get(Operation.LOAD).contains(declaring)) {
                recorder.uncertain("Context loads of the delegate class "
                        + (declaring == null ? type : declaring).getName() + " cannot be observed");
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

    private void push(String where, Start start) {
        if (!recorder.enabled()) {
            return;
        }
        Call call = Call.IGNORED;
        try {
            call = start.run();
        } catch (Throwable e) {
            recorder.uncertain("Internal error at the start of the operation " + where + ": " + Failures.text(e));
        }
        enter(open.get(), call);
    }

    private void enter(Open thread, Call call) {
        thread.calls.push(call);
        started(thread, call);
    }

    private void started(Open thread, Call call) {
        if (call.keeps()) {
            if (call.kind == Kind.KEPT) {
                thread.kept++;
            } else if (call.kind == Kind.CALLBACK) {
                thread.callbacks++;
            }
            recorder.keepStarted(call.window);
        } else if (call.window != null) {
            recorder.bootStarted(call.window);
        }
    }

    private void finished(Open thread, Call call) {
        if (call.keeps()) {
            if (call.kind == Kind.KEPT) {
                thread.kept--;
            } else if (call.kind == Kind.CALLBACK) {
                thread.callbacks--;
            }
            recorder.keepFinished(call.window);
        } else if (call.window != null) {
            recorder.bootFinished(call.window);
        }
    }

    /** @param finish what to do before the window of the call ends, or null */
    private void pop(String where, Finish finish) {
        if (!recorder.enabled()) {
            return;
        }
        Open thread = open.get();
        Call call = thread.calls.poll();
        if (call == null) {
            recorder.uncertain("The operation " + where + " finished but never started");
            return;
        }
        if (finish != null) {
            try {
                finish.run(call);
            } catch (Throwable e) {
                recorder.uncertain("Internal error at the end of the operation " + where + ": " + Failures.text(e));
            }
        }
        finished(thread, call);
    }

    /** The same for a window with a result, without an object for the call: callbacks end here. */
    private void finish(Object result, String where, boolean callback) {
        if (!recorder.enabled()) {
            return;
        }
        Open thread = open.get();
        Call call = thread.calls.poll();
        if (call == null) {
            recorder.uncertain(source(where, callback) + " finished but never started");
            return;
        }
        if (result != null) {
            try {
                returned(thread, call, result, where, callback);
            } catch (Throwable e) {
                recorder.uncertain("Internal error at the end of " + source(where, callback) + ": " + Failures.text(e));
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
            recorder.uncertain("Internal error inside of an observed call: " + Failures.text(e));
            return;
        }
        thread.calls.pop();
        finished(thread, call);
        enter(thread, next);
    }

    /**
     * What a window returned, before the window ends. A call that is no window, and that is inside of none, keeps
     * nothing: its result is the business of whoever called.
     *
     * <p>A future of the JDK that is not complete keeps every enclosing window that can decide its fate open until it
     * completes, on whatever thread: an object window stands for all, while nested containers and callbacks each count
     * on their own. Only such a future is asked and told anything. Every other object whose value
     * may come later, see {@link Asynchronous}, cannot be followed, and what makes its value would be missing. That
     * makes the recording uncertain if the running segment (which still has every enclosing window open) belongs to
     * the boot set, and only then: the same object in a window that keeps nothing is ordinary.
     */
    private void returned(Open thread, Call call, Object result, String where, boolean callback) {
        if (!call.keeps() && call.kind != Kind.NESTED) {
            return;
        }
        if (result.getClass() == CompletableFuture.class) {
            CompletableFuture<?> future = (CompletableFuture<?>) result;
            if (!future.isDone()) {
                List<String> windows = enclosingWindows(thread, call);
                if (windows.size() == 1) {
                    String window = windows.getFirst();
                    recorder.keepStarted(window);
                    future.whenComplete((value, error) -> recorder.keepFinished(window));
                } else {
                    for (String window : windows) {
                        recorder.keepStarted(window);
                    }
                    future.whenComplete((value, error) -> {
                        for (String window : windows) {
                            recorder.keepFinished(window);
                        }
                    });
                }
            }
            return;
        }
        String type = Asynchronous.typeOf(result);
        if (type == null || Asynchronous.isComplete(result)) {
            return;
        }
        recorder.uncertainIfKept(source(where, callback) + (callback ? "" : subject(thread, call))
                + " returned a " + type + " of the class " + Asynchronous.className(result.getClass())
                + ", whose value may be made after the method has returned: the recorder cannot follow that"
                + (callback ? ". If its library asks the method each time and keeps nothing, name the contract as "
                        + "a.b.Type.method in " + Callbacks.POLICY_OPTION : ""));
    }

    /**
     * The windows that govern a future returned by {@code ended}, considering {@code ended} and every enclosing call
     * still open on this thread. An object window puts everything into the boot set and stands for all; otherwise
     * every distinct enclosing container and callback window counts, because each may have a different fate.
     *
     * <p>A boot that the thread is in needs no window of its own here. Its test class uses a context, so what a
     * callback of the boot opens is carried by {@link RecorderState} as the window of a context user, and the
     * container of a boot is kept.
     */
    private static List<String> enclosingWindows(Open thread, Call ended) {
        if (thread.kept > 0 || ended.kind == Kind.KEPT) {
            return List.of(BootRecorder.KEPT);
        }
        List<String> windows = null;
        String single = null;
        boolean hasCallback = ended.kind == Kind.CALLBACK || thread.callbacks > 0;
        if (ended.keeps() && !BootRecorder.CALLBACKS.equals(ended.window)) {
            single = ended.window;
        }
        for (Call outer : thread.calls) {
            if (outer.keeps() && !BootRecorder.CALLBACKS.equals(outer.window)) {
                if (single == null) {
                    single = outer.window;
                } else if (!single.equals(outer.window)) {
                    if (windows == null) {
                        windows = new ArrayList<>(3);
                        windows.add(single);
                    }
                    if (!windows.contains(outer.window)) {
                        windows.add(outer.window);
                    }
                }
            }
        }
        if (hasCallback) {
            if (single == null) {
                return List.of(BootRecorder.CALLBACKS);
            }
            if (windows == null) {
                return List.of(single, BootRecorder.CALLBACKS);
            }
            windows.add(BootRecorder.CALLBACKS);
            return List.copyOf(windows);
        }
        return windows != null ? List.copyOf(windows) : List.of(single);
    }

    private static String source(String where, boolean callback) {
        return !callback ? "The operation " + where : where == null ? "A callback" : "The callback " + where;
    }

    /** What an operation was for: the bean that it made, or the method that the cache aspect handles on this thread. */
    private static String subject(Open thread, Call ended) {
        if (ended.key instanceof String bean) {
            return ", for the bean " + bean + ",";
        }
        Object method = ended.key;
        for (Call call : thread.calls) {
            if (method instanceof Method) {
                break;
            }
            method = call.key;
        }
        return method instanceof Method cached
                ? ", for the cached method " + cached.getDeclaringClass().getName() + "." + cached.getName() + ","
                : "";
    }

    private Call startLoad(Object delegate, Object key, boolean asksCache) throws Exception {
        if (!isA(delegate, DELEGATE)) {
            return Call.IGNORED;
        }
        recorder.contextUsed();
        return asksCache ? new Call(Kind.LOADING, key, null, null) : miss(key);
    }

    private Call miss(Object key) throws Exception {
        List<Object> active = outermost() ? activeContexts() : null;
        synchronized (this) {
            openMisses++;
            return new Call(Kind.MISS, key, window(key), active);
        }
    }

    /** A cache pauses and restarts contexts while it answers, and after it has answered that it has the context. */
    private Call startSwitch() {
        Call outer = open.get().calls.peek();
        if (outer == null || (outer.kind != Kind.HIT && outer.kind != Kind.LOADING)) {
            return Call.IGNORED;
        }
        synchronized (this) {
            return new Call(Kind.SWITCH, null, window(outer.key), null);
        }
    }

    private String window(Object key) {
        return windowNames == null ? "load-" + ++windowCount : windowNames.apply(key);
    }

    private Call cachePart(Object method) {
        Open thread = open.get();
        Call outer = thread.calls.peek();
        return outer != null && outer.kind == Kind.UNCACHED ? Call.UNCACHED : thread.kept(method);
    }

    /** @param name the name of the bean that the container makes, or null */
    private synchronized Call startKeep(Kind kind, Object container, Object name) {
        containers.removeIf(known -> known.object.get() == null);
        for (Container known : containers) {
            if (known.object.get() == container) {
                return new Call(kind, name, known.id, null);
            }
        }
        String id = "container-" + ++containerCount;
        containers.add(new Container(new WeakReference<>(container), id));
        // What a load of the TestContext framework makes is part of the context that it hands out.
        boolean handedOut = open.get().calls.stream().anyMatch(call -> call.kind == Kind.MISS);
        // Here, so that no other thread opens a window of this container first.
        recorder.containerStarted(id, handedOut);
        return new Call(kind, name, id, null);
    }

    /** A collection of the JDK is read. One of another kind may be of the application, and counts as keeping. */
    private static boolean keepsResult(Object operations) {
        if (operations == null) {
            return false;
        }
        if (!(operations instanceof Collection<?> collection) || operations.getClass().getClassLoader() != null) {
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
        Registered registered = register(call, context);
        if (registered.unexplained) {
            recorder.uncertain("A context that no observed load has made came from the context cache");
        }
        if (call.activeBefore != null) {
            for (Object earlier : call.activeBefore) {
                if (!isActive(earlier)) {
                    recorder.contextEvicted();
                }
            }
        }
        // A delegate that calls another one finishes twice with the same context.
        if (registered.isNew) {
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
        Class<?> contextType = supertype(context.getClass(), CONTEXT);
        if (contextType == null) {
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
        Class<?> type = null;
        // Both base classes of Spring have a final method for this. Another one could do anything.
        if (declaredBySpring(context.getClass().getMethod("getBeanFactory"))) {
            try {
                type = contextType.getMethod("getBeanFactory").invoke(context).getClass();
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

    /**
     * Only for the statistics: whether this configuration has not booted a context before. Two configurations that are
     * equal are not told from two that differ, because only the classes of the application could say so; so this is
     * the same test class once more, for example after {@code @DirtiesContext}.
     */
    private synchronized boolean firstBoot(Object key) {
        booted.removeIf(known -> known.get() == null);
        if (has(booted, key)) {
            return false;
        }
        booted.add(new WeakReference<>(key));
        return true;
    }

    /**
     * @param isNew       this load is the one that brought a new context
     * @param unexplained a context came from the cache that no load has made
     */
    private record Registered(boolean isNew, boolean unexplained) {
    }

    private synchronized Registered register(Call call, Object context) {
        if (call.kind == Kind.MISS) {
            openMisses--;
        }
        boolean isNew = false;
        contexts.removeIf(known -> known.get() == null);
        if (context != null && call.kind != Kind.IGNORED && !has(contexts, context)) {
            if (call.kind == Kind.HIT && openMisses > 0) {
                // It is in the cache, and the thread that loaded it may not have come here yet: its load says.
                if (!has(unexplained, context)) {
                    unexplained.add(new WeakReference<>(context));
                }
            } else {
                contexts.add(new WeakReference<>(context));
                isNew = true;
            }
        }
        unexplained.removeIf(known -> known.get() == null || has(contexts, known.get()));
        boolean left = openMisses == 0 && !unexplained.isEmpty();
        if (openMisses == 0) {
            unexplained.clear();
        }
        return new Registered(isNew, left);
    }

    private static boolean has(List<WeakReference<Object>> known, Object object) {
        for (WeakReference<Object> reference : known) {
            if (reference.get() == object) {
                return true;
            }
        }
        return false;
    }

    /** Asks the contexts without the lock: a context answers with code of Spring, which may wait for another thread. */
    private List<Object> activeContexts() throws ReflectiveOperationException {
        List<Object> result = new ArrayList<>();
        synchronized (this) {
            for (WeakReference<Object> known : contexts) {
                Object context = known.get();
                if (context != null) {
                    result.add(context);
                }
            }
        }
        List<Object> active = new ArrayList<>();
        for (Object context : result) {
            if (isActive(context)) {
                active.add(context);
            }
        }
        return active;
    }

    /** Only for the statistics. A context with a method of its own for this is not asked and counts as active. */
    private static boolean isActive(Object context) throws ReflectiveOperationException {
        Class<?> type = supertype(context.getClass(), CONTEXT);
        if (type == null || !declaredBySpring(context.getClass().getMethod("isActive"))) {
            return true;
        }
        return (boolean) type.getMethod("isActive").invoke(context);
    }

    private static boolean declaredBySpring(Method method) {
        return method.getDeclaringClass().getName().startsWith("org.springframework.");
    }

    private static boolean isA(Object object, String type) {
        return supertype(object.getClass(), type) != null;
    }

    /** The type with this name that a class has, or null. */
    private static Class<?> supertype(Class<?> candidate, String type) {
        List<Class<?>> found = SUPERTYPES.computeIfAbsent(type, name -> new ClassValue<>() {
            @Override
            protected List<Class<?>> computeValue(Class<?> subtype) {
                Class<?> supertype = Supertypes.find(subtype, Set.of(name));
                return supertype == null ? List.of() : List.of(supertype);
            }
        }).get(candidate);
        return found.isEmpty() ? null : found.getFirst();
    }
}
