package com.triumphinteractive.testgate.runtime;

import java.lang.ref.WeakReference;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Decides which test classes and boots a segment belongs to.
 *
 * <p><b>Concurrency.</b> All mutable recording state of this class is guarded by its intrinsic lock. This lock may be
 * held while the lock of {@link HitStore} is taken, never the other way round; {@link ContextLoads} may call this class
 * while holding its own lock (in {@code startKeep}), never the reverse. {@link #uncertain} takes no lock because class
 * loading calls it. Completion actions registered on a {@code CompletableFuture} call only {@link #keepFinished} on
 * whichever thread completes the future, without holding any lock of {@link ContextLoads}. The garbage collector is
 * asked without a lock too, by the thread that starts a test class or ends the test plan.
 */
final class RecorderState {

    private static final String INITIALIZER = "<clinit>()V";
    /** What puts methods into the boot set, for {@link #summary}. A container has a text of its own. */
    private static final String BOOTS = "boots of contexts";
    private static final String OBJECTS = "objects of frameworks that nothing sees end";
    private static final String CALLBACKS = "callbacks in test classes that use something that is kept";
    private static final String BEFORE = "what ran before the first test class";
    private static final int CAUSES = 5;
    /** A context that a whole test run uses can make any number of objects. */
    private static final int OBJECTS_OF_A_CONTAINER = 10_000;
    /** From here on, the time that the questions to the collector take is worth a word. */
    private static final int MANY_COLLECTIONS = 10;
    private static final long LONG_COLLECTIONS = 5_000_000_000L;

    private final HitStore store = new HitStore();
    private final String task;
    private final ShardFile shard;
    private final long startNanos = System.nanoTime();
    private final Set<String> uncertain = new ConcurrentSkipListSet<>();

    private final List<Segment> segments = new ArrayList<>();
    private final List<Segment> openGaps = new ArrayList<>();
    /** The segments that can still get hits. Many windows of the same kind need only one of them. */
    private final Map<Credit, Segment> reusable = new HashMap<>();
    private final Map<String, Integer> openTests = new LinkedHashMap<>();
    /** Those of the open test classes that are suites. */
    private final Set<String> openSuites = new HashSet<>();
    private final Set<String> startedTests = new TreeSet<>();
    private final Set<String> contextTests = new TreeSet<>();
    private final List<String> openBoots = new ArrayList<>();
    /** The container of each open keep window that has one. */
    private final List<String> openKeeps = new ArrayList<>();
    /** The open windows of callbacks, and those of objects that nothing sees end. */
    private int openCallbacks;
    private int openObjects;
    /**
     * The test classes before a callback window that was still open when the next test class started, whether it
     * began in such a class or in the gap after it: kept as a conservative union until {@link #openCallbacks} returns
     * to zero. Empty in the steady state. This is decided when a test class starts, and not at the window, so that a
     * window between two test classes costs no more than one inside of a test class.
     */
    private final Set<String> carriedCallbackOpeners = new HashSet<>();
    /** Whether a callback window that is open began before the first test class: it belongs to no test class. */
    private boolean callbackFromTheStart;
    /**
     * The segment of each combination of these two kinds of windows, as long as nothing else changes. Such windows open
     * and close for every call of a callback, so their switch must cost nothing.
     */
    private final Segment[] known = new Segment[4];
    /** The segment without any window, for the threads that no window waits for. */
    private Segment unguarded;
    private final OpenWindows windows = new OpenWindows();
    /**
     * The containers that no test class has outlived yet, with the segments that wait for their fate. Destroyed before
     * a test class ends, a container was made by that class for itself. Every other one is kept: by a context cache, by
     * a static field, by whatever.
     */
    private final Map<String, List<Segment>> fresh = new HashMap<>();
    /** The containers that nothing hands out, so that any test class may read them: of these, the fresh ones. */
    private final Set<String> freshForAll = new HashSet<>();
    /** Of these, the ones that are kept and have not been destroyed. While there is one, every test class is a user. */
    private final Set<String> keptForAll = new LinkedHashSet<>();
    /** The class and the origin of each container that has not been destroyed, for the notes. */
    private final Map<String, String> made = new HashMap<>();
    /** How many test classes started while such a container was the first of {@link #keptForAll}. */
    private final Map<String, Integer> usersByOrigin = new TreeMap<>();
    /**
     * The containers that nothing hands out and that have not been destroyed, each followed by what it made: whether
     * something still reaches one of these objects says whether a later test class can.
     */
    private final Map<String, List<WeakReference<Object>>> objects = new HashMap<>();
    /** Of these, the ones in whose windows code of the project ran, or may have run. */
    private final Set<String> ranProjectCode = new HashSet<>();
    /** Of these, the ones with which Spring reads its table of SQL error codes. */
    private final Set<String> ofErrorCodes = new HashSet<>();
    /** The same if the project adds a table to it that names translators, see {@link ErrorCodeTable#hasOnlyRows}. */
    private final Set<String> withOwnTranslators = new HashSet<>();
    /** Of these, the ones that belong together, see {@link #relate}: each one has the same set. */
    private final Map<String, Set<String>> related = new HashMap<>();
    /** Asks the JVM to collect its garbage. Another one only for a test. */
    Runnable collector = System::gc;
    private int collections;
    private long collectionNanos;
    /** The fresh containers that were there when a test class ended. The next one to start decides about them. */
    private final Set<String> left = new HashSet<>();
    /** Segments that get no more hits, until the store is told after the next switch. */
    private final List<Segment> closing = new ArrayList<>();
    /** The segment that gets the hits now. */
    private Segment running;
    private String lastTest;
    private int runningPlans;
    private int boots;
    private int evictions;
    private boolean contextUsedInGap;
    private boolean agentAttached;
    /** The shard of the last plan is complete, and no other plan has begun. */
    private boolean finished;

    /** What a segment is credited to, apart from the test class that ends a gap. */
    private record Credit(boolean boot, String cause, boolean gap, Set<String> tests, Set<String> fresh, boolean callbacks,
            Set<String> callbackOpeners, boolean usedIfEntered, boolean aside) {
    }

    RecorderState(String task, ShardFile shard) {
        this.task = task;
        this.shard = shard;
        begin();
    }

    /** Creates the recorder of this JVM from the system properties. */
    static RecorderState start() {
        String task = System.getProperty("testgate.task");
        String directory = System.getProperty("testgate.shards");
        RecorderState state = new RecorderState(task == null ? "" : task,
                directory == null ? null : new ShardFile(Path.of(directory), ProcessHandle.current().pid()));
        if (task == null) {
            state.uncertain("The system property testgate.task is missing");
        }
        if (directory == null) {
            System.err.println("Test Gate: testgate.shards is missing, the recording is lost");
        }
        // A JVM that dies without running the shutdown hook leaves this incomplete shard behind.
        print(state.write(false));
        Runtime.getRuntime().addShutdownHook(new Thread(state::shutdown, "test-gate-shard"));
        return state;
    }

    HitStore store() {
        return store;
    }

    synchronized int segments() {
        return segments.size();
    }

    void uncertain(String reason) {
        uncertain.add(reason);
    }

    /** Uncertain only if what runs now turns out to belong to the boot set. */
    synchronized void uncertainIfKept(String reason) {
        running.doubts.add(reason);
    }

    synchronized void agentAttached() {
        agentAttached = true;
    }

    void planStarted() {
        String note;
        synchronized (this) {
            if (!agentAttached) {
                uncertain("The recording agent is not attached");
            }
            if (runningPlans++ > 0) {
                uncertain("Two test plans ran at the same time");
            }
            finished = false;
            note = write(false);
        }
        print(note);
    }

    void planFinished() {
        decideLeft(null);
        String note;
        String summary;
        synchronized (this) {
            runningPlans--;
            finished = isIdle();
            Map<String, Set<String>> causes = new TreeMap<>();
            note = write(finished, causes);
            summary = finished ? summary(causes) : null;
        }
        print(note);
        print(summary);
    }

    /** What put the most classes into the boot set. Only for the reader of the log: no shard has it. */
    private String summary(Map<String, Set<String>> causes) {
        String cost = collections <= MANY_COLLECTIONS && collectionNanos < LONG_COLLECTIONS ? null
                : collections + " garbage collections in " + (collectionNanos / 1_000_000) + " ms asked whether something "
                        + "still reaches the bean factories and contexts that test classes left. A test that destroys "
                        + "its own needs none";
        if (causes.isEmpty()) {
            return cost == null ? null : "Test Gate: in this JVM of " + task + ", " + cost;
        }
        Set<String> classes = new HashSet<>();
        causes.values().forEach(classes::addAll);
        List<String> parts = new ArrayList<>();
        causes.entrySet().stream().sorted((a, b) -> b.getValue().size() - a.getValue().size()).limit(CAUSES)
                .forEach(cause -> parts.add(cause.getValue().size() + " by " + cause.getKey()));
        usersByOrigin.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(CAUSES)
                .forEach(origin -> parts.add(origin.getValue() + " test class(es) count as users of something "
                        + "that is kept because they started after " + origin.getKey() + " was left"));
        if (cost != null) {
            parts.add(cost);
        }
        return "Test Gate: the boot set of this JVM of " + task + " has methods of " + classes.size()
                + " class(es), and an edit of one of them runs all tests of the task: " + String.join("; ", parts);
    }

    /**
     * Every test has its result when the last plan has finished. What the JVM does after that, for example the hooks
     * that close contexts while this one runs, would change the shard by chance.
     */
    void shutdown() {
        String note = null;
        synchronized (this) {
            if (!finished) {
                note = write(isIdle());
            }
        }
        print(note);
    }

    /** Never with the lock: the stream belongs to the build. */
    private static void print(String note) {
        if (note != null) {
            System.err.println(note);
        }
    }

    /** The same for the class of a suite, which stays the test class for all that its members do. */
    void suiteStarted(String suiteClass) {
        decideLeft(suiteClass);
        synchronized (this) {
            openSuites.add(suiteClass);
            started(suiteClass);
        }
    }

    /**
     * An initializer of the test class runs, before the platform says that the class starts. If a suite is running,
     * the class is a member of it: the engine of the suites and the others run one after the other.
     *
     * @return the test class that the initializer belongs to, for the call of {@link #testFinished}
     */
    String initializerStarted(String testClass) {
        decideLeft(testClass);
        synchronized (this) {
            String owner = openSuites.size() == 1 ? openSuites.iterator().next() : testClass;
            started(owner);
            return owner;
        }
    }

    void testStarted(String testClass) {
        decideLeft(testClass);
        started(testClass);
    }

    /**
     * Decides about the containers that the last test class left. The engine lets go of the test instance only after it
     * has reported the end of the class, so this is the first moment that can tell. The collector says what is still
     * reached. It is asked only if something was left, and here, so that no result depends on when it runs by itself. A
     * JVM that ignores the question keeps everything.
     *
     * @param next the test class that starts, or null at the end of the test plan
     */
    private void decideLeft(String next) {
        synchronized (this) {
            if (!openTests.isEmpty()) {
                return;
            }
            if (next != null && next.equals(lastTest)) {
                // The class goes on, after the initializers of its shared fields.
                left.clear();
            }
            if (left.isEmpty()) {
                return;
            }
        }
        long begin = System.nanoTime();
        WeakReference<Object> unused = unused();
        collector.run();
        boolean collected = unused.get() == null;
        long nanos = System.nanoTime() - begin;
        List<String> notes = new ArrayList<>();
        synchronized (this) {
            if (collected) {
                collections++;
                collectionNanos += nanos;
            }
            store.collect();
            fresh.forEach((container, itsSegments) -> {
                if (objects.containsKey(container) && itsSegments.stream().anyMatch(segment -> !segment.entered.isEmpty())) {
                    ranProjectCode.add(container);
                }
            });
            // All answers come before the first consequence, which changes what the others are asked about.
            Set<String> gone = new HashSet<>(left);
            gone.removeIf(container -> !collected || !isGone(container));
            for (String container : List.copyOf(left)) {
                if (gone.contains(container)) {
                    settle(container, false);
                    untrack(container);
                } else {
                    keep(container, state(container, collected), lastTest, notes);
                }
            }
            // One that was kept before ends in the same way: from now on nobody can read it.
            for (String container : List.copyOf(keptForAll)) {
                if (collected && isGone(container)) {
                    keptForAll.remove(container);
                    untrack(container);
                }
            }
            begin();
        }
        notes.forEach(RecorderState::print);
    }

    /** No variable of the caller reaches the object, so a collector that works takes it. */
    private static WeakReference<Object> unused() {
        return new WeakReference<>(new Object());
    }

    /** What the last question to the collector says about a container that is kept, for the note. */
    private String state(String container, boolean collected) {
        if (!collected) {
            return ". This JVM did not collect its garbage when it was asked to, so nothing says whether anything still "
                    + "reaches it";
        }
        Object reached = reached(container);
        return reached == null ? "" : ". Something still reaches it, or what it or a container with it made: an object of "
                + "the class " + reached.getClass().getName();
    }

    /** Neither the container nor one that belongs to it is reached. */
    private boolean isGone(String container) {
        return objects.containsKey(container) && reached(container) == null
                // In an open window something is still made for it, for example the value of a future.
                && related.getOrDefault(container, Set.of(container)).stream().noneMatch(openKeeps::contains);
    }

    /**
     * The container, one that belongs to it, or something that they made, if somebody still has it. What a container
     * made counts only if code of the project ran in its windows. Otherwise nobody can miss such code, and a library
     * may keep what it read with a container of its own, as Spring does with the SQL error codes.
     */
    private Object reached(String container) {
        for (String member : related.getOrDefault(container, Set.of(container))) {
            List<WeakReference<Object>> known = objects.getOrDefault(member, List.of());
            for (WeakReference<Object> object : ranProjectCode.contains(member) || known.isEmpty() ? known
                    : known.subList(0, 1)) {
                Object reached = object.get();
                if (reached != null) {
                    return reached;
                }
            }
        }
        return null;
    }

    /**
     * Containers whose windows are open together belong together: a context and its bean factory, an application and
     * its context. What one did, others have in their beans: a refresh configures a bean that the bean factory made, or
     * changes the definition of one that it makes later. A container that is kept needs that no more: whatever runs in its
     * windows is in the boot set.
     */
    private void relate(String container) {
        if (!objects.containsKey(container) || !fresh.containsKey(container)) {
            return;
        }
        for (String open : openKeeps) {
            Set<String> group = related.get(container);
            Set<String> other = related.get(open);
            if (open.equals(container) || !objects.containsKey(open) || !fresh.containsKey(open)
                    || group != null && group == other) {
                continue;
            }
            Set<String> all = new LinkedHashSet<>(group == null ? Set.of(container) : group);
            all.addAll(other == null ? Set.of(open) : other);
            all.forEach(member -> related.put(member, all));
        }
    }

    /** The container has ended. */
    private void untrack(String container) {
        objects.remove(container);
        ranProjectCode.remove(container);
        ofErrorCodes.remove(container);
        withOwnTranslators.remove(container);
        Set<String> group = related.remove(container);
        if (group != null) {
            group.remove(container);
        }
    }

    /** Nothing can prove any more that the container or one that belongs to it is gone. */
    private void neverGone(String container) {
        List.copyOf(related.getOrDefault(container, Set.of(container))).forEach(this::untrack);
    }

    /** The container is kept, and if it costs the later test classes their precision, a note says so. */
    private void keep(String container, String state, String testClass, List<String> notes) {
        boolean readByAll = freshForAll.contains(container) && !withOwnTranslators.contains(container);
        settle(container, true);
        // Not uncertain, but it costs: the callbacks of the later test classes go to the boot set. One note is enough.
        if (readByAll && notes.isEmpty()) {
            notes.add("Test Gate: a bean factory or an application context that was made during test class "
                    + testClass + " was not destroyed when the class ended. Nothing says who reads it, so every "
                    + "test class after it counts as a user of what is kept" + state);
        }
    }

    private synchronized void started(String testClass) {
        if (openTests.merge(testClass, 1, Integer::sum) > 1) {
            return;
        }
        if (openTests.size() > 1) {
            uncertain("Test classes overlapped: " + String.join(", ", new TreeSet<>(openTests.keySet())));
        }
        if (!openBoots.isEmpty()) {
            uncertain("Test class " + testClass + " started while a context booted");
        }
        for (Segment gap : openGaps) {
            gap.next = testClass;
        }
        openGaps.clear();
        forget(Credit::gap);
        if (!keptForAll.isEmpty()) {
            usersByOrigin.merge(origin(keptForAll.iterator().next()), 1, Integer::sum);
        }
        if (contextUsedInGap || !keptForAll.isEmpty()) {
            contextUsedInGap = false;
            contextTests.add(testClass);
        }
        if (openCallbacks > 0 && openTests.size() == 1) {
            // A window outlives the test class before, or the gap. Until now its segments had that class as their own.
            if (lastTest == null) {
                callbackFromTheStart = true;
            } else {
                carriedCallbackOpeners.add(lastTest);
            }
        }
        startedTests.add(testClass);
        if (openTests.size() == 1) {
            windows.testStarted();
        }
        begin();
    }

    void testFinished(String testClass) {
        finished(testClass).forEach(RecorderState::print);
    }

    /** @return notes for the build */
    private synchronized List<String> finished(String testClass) {
        List<String> notes = new ArrayList<>();
        Integer depth = openTests.get(testClass);
        if (depth == null) {
            uncertain("Test class " + testClass + " finished but never started");
        } else if (depth > 1) {
            openTests.put(testClass, depth - 1);
        } else {
            if (!openBoots.isEmpty()) {
                uncertain("Test class " + testClass + " finished while a context booted");
            }
            openTests.remove(testClass);
            openSuites.remove(testClass);
            // Whatever lives on now is there for the test classes that follow, unless nothing reaches it by then.
            for (String container : List.copyOf(fresh.keySet())) {
                if (objects.containsKey(container)) {
                    left.add(container);
                } else {
                    keep(container, "", testClass, notes);
                }
            }
            forget(credit -> credit.tests.contains(testClass));
            lastTest = testClass;
            if (openTests.isEmpty()) {
                windows.testFinished();
            }
            begin();
        }
        return notes;
    }

    synchronized void bootStarted(String contextId) {
        openBoots.add(contextId);
        begin();
    }

    synchronized void bootFinished(String contextId) {
        if (openBoots.remove(contextId)) {
            begin();
        } else {
            uncertain("Boot of context " + contextId + " finished but never started");
        }
    }

    /** Must come before the first window of the container. A container that is not announced counts as kept. */
    synchronized void containerStarted(String container, boolean handedOut) {
        fresh.put(container, new ArrayList<>());
        if (!handedOut) {
            freshForAll.add(container);
        }
    }

    /** @param object the container, for {@link #decideLeft} */
    synchronized void containerStarted(String container, boolean handedOut, WeakReference<Object> object) {
        containerStarted(container, handedOut);
        Object known = object.get();
        made.put(container, (known == null ? "a container" : "the " + known.getClass().getName()) + " made "
                + (!openTests.isEmpty() ? "during test class " + openTests.keySet().iterator().next()
                        : lastTest != null ? "after test class " + lastTest : "before the first test class"));
        // The context cache reaches what it hands out, and it says when that ends.
        if (!handedOut) {
            objects.put(container, new ArrayList<>(List.of(object)));
            if (known != null && isReadingErrorCodes()) {
                ClassLoader spring = known.getClass().getClassLoader();
                URL own = spring == null ? null : spring.getResource(ErrorCodeTable.FILE);
                if (spring != null && own == null) {
                    ofErrorCodes.add(container);
                } else if (own != null && ErrorCodeTable.hasOnlyRows(own)) {
                    withOwnTranslators.add(container);
                }
            }
        }
    }

    /**
     * Whether Spring reads its own table of SQL error codes on this thread. It does so once in a JVM, with a bean factory
     * for it, and keeps the codes in a static field. They are data of Spring, whatever code of the project runs at the
     * same time, for example a filter of the log. With a table of the project, that code may have made some of them.
     */
    private static boolean isReadingErrorCodes() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(ErrorCodeTable.ROW + "Factory") && frame.getMethodName().equals("<init>")));
    }

    synchronized void containerMade(String container, Object object) {
        List<WeakReference<Object>> known = objects.get(container);
        // The JVM keeps such an object for itself, and it leads to nothing of the project.
        if (known != null && !(object instanceof String || object instanceof Number || object instanceof Boolean
                || object instanceof Character || object instanceof Enum || object instanceof Class
                || object instanceof ClassLoader
                || ofErrorCodes.contains(container) && object.getClass().getName().equals(ErrorCodeTable.ROW))) {
            known.add(new WeakReference<>(object));
            if (known.size() > OBJECTS_OF_A_CONTAINER) {
                neverGone(container);
            }
        }
    }

    private String origin(String container) {
        return made.getOrDefault(container, "a container");
    }

    synchronized void containerDestroyed(String container) {
        untrack(container);
        if (fresh.containsKey(container)) {
            // Its test class has ended already if it was left, so it lived on.
            settle(container, left.contains(container));
            begin();
        }
        keptForAll.remove(container);
    }

    /**
     * The first container ends when the second one does. Without a second one, or with one whose fate is known already,
     * nothing will say when it ends, so it is kept. The end of a window of the first container must follow.
     */
    synchronized void containerFollows(String container, String other) {
        if (!fresh.containsKey(container)) {
            return;
        }
        if (other != null && !fresh.containsKey(other)) {
            // The second one is kept, and it says when both end.
            freshForAll.remove(container);
        }
        if (other == null || !fresh.containsKey(other)) {
            settle(container, true);
            return;
        }
        if (freshForAll.remove(container)) {
            freshForAll.add(other);
        }
        forgetKnown();
        List<WeakReference<Object>> own = objects.get(container);
        List<WeakReference<Object>> ofOther = objects.get(other);
        if (own == null) {
            neverGone(other);
        } else if (ofOther != null) {
            // Not the first container itself: nothing can start it again without a window.
            ofOther.addAll(own.subList(1, own.size()));
            if (ranProjectCode.contains(container)) {
                ranProjectCode.add(other);
            }
        }
        untrack(container);
        left.remove(container);
        for (Segment segment : fresh.remove(container)) {
            segment.fresh.remove(container);
            if (segment.fresh.add(other)) {
                fresh.get(other).add(segment);
            }
            // It has another credit now. The window of the first container is about to end, so it is not needed again.
            reusable.values().remove(segment);
            closing.add(segment);
        }
    }

    synchronized void keepStarted(String container) {
        boolean known = windows.known();
        windows.open();
        started(container, known != windows.known());
    }

    /** The same window goes on without its thread, until {@link #keepCompleted} on any thread. */
    synchronized void keepContinues(String container) {
        boolean first = windows.known();
        windows.openUnknown();
        started(container, first);
    }

    /** @param again the threads of the windows are not known any more, so the segment aside is not one either */
    private void started(String container, boolean again) {
        if (BootRecorder.CALLBACKS.equals(container)) {
            if (openCallbacks++ == 0 || again) {
                toggle();
            }
        } else if (BootRecorder.KEPT.equals(container)) {
            if (openObjects++ == 0 || again) {
                toggle();
            }
        } else {
            if (!fresh.containsKey(container) && objects.containsKey(container)) {
                // It is kept, and its hits are not its own any more.
                ranProjectCode.add(container);
            }
            relate(container);
            openKeeps.add(container);
            begin();
        }
    }

    synchronized void keepFinished(String container) {
        boolean known = windows.known();
        windows.close();
        ended(container, known != windows.known());
    }

    synchronized void keepCompleted(String container) {
        keepOthers();
        windows.closeUnknown();
        ended(container, windows.known());
    }

    /**
     * A window returns a future. Its value can come from an action that the window attached to something else, and that
     * ran on the thread that completed it, before the window ended and without a wait. So nothing went aside rightly.
     */
    synchronized void keepOthers() {
        if (windowOpen()) {
            store.join(unguarded);
        }
    }

    private boolean windowOpen() {
        return openCallbacks > 0 || openObjects > 0 || !openKeeps.isEmpty();
    }

    private void ended(String container, boolean again) {
        end(container, again);
        if (!windowOpen()) {
            store.windowsEnd();
        }
    }

    private void end(String container, boolean again) {
        if (BootRecorder.CALLBACKS.equals(container) && openCallbacks > 0) {
            if (--openCallbacks == 0) {
                boolean hadCarried = callbackFromTheStart || !carriedCallbackOpeners.isEmpty();
                callbackFromTheStart = false;
                carriedCallbackOpeners.clear();
                if (hadCarried) {
                    begin();
                } else {
                    toggle();
                }
            } else if (again) {
                toggle();
            }
        } else if (BootRecorder.KEPT.equals(container) && openObjects > 0) {
            if (--openObjects == 0 || again) {
                toggle();
            }
        } else if (openKeeps.remove(container)) {
            begin();
        } else {
            uncertain("A window of container " + container + " finished but never started");
        }
    }

    synchronized void contextBooted() {
        boots++;
    }

    synchronized void contextEvicted() {
        evictions++;
    }

    synchronized void contextUsed() {
        if (openTests.isEmpty()) {
            contextUsedInGap = true;
            if (lastTest != null) {
                contextTests.add(lastTest);
            }
        }
        contextTests.addAll(openTests.keySet());
    }

    synchronized Map<String, Object> toShard(boolean complete) {
        return toShard(complete, new TreeMap<>());
    }

    /** @param causes gets what put classes into the boot set, with these classes */
    private Map<String, Object> toShard(boolean complete, Map<String, Set<String>> causes) {
        store.collect();
        Map<String, Set<String>> boot = new TreeMap<>();
        Map<String, Set<String>> tests = new TreeMap<>();
        Set<String> initialized = new TreeSet<>();
        Set<String> contextUsers = new TreeSet<>(contextTests);
        Set<String> compiling = new TreeSet<>();
        Set<String> reasons = new TreeSet<>(uncertain);
        startedTests.forEach(test -> tests.put(test, new TreeSet<>()));
        for (Segment segment : segments) {
            // A container that nothing has destroyed so far counts as kept.
            if (!segment.fresh.isEmpty() || (segment.usedIfEntered && !segment.entered.isEmpty())) {
                contextUsers.addAll(users(segment));
            }
        }
        int gapFlushes = 0;
        for (Segment segment : segments) {
            if (segment.gap && segment.next != null && !segment.entered.isEmpty()) {
                gapFlushes++;
            }
            // A library that a context user calls may live as long as the context.
            boolean inBoot = segment.boot || !segment.fresh.isEmpty()
                    || (segment.callbacks && (!Collections.disjoint(users(segment), contextUsers)
                            || !Collections.disjoint(segment.callbackOpeners, contextUsers)));
            if (inBoot || segment.first) {
                reasons.addAll(segment.doubts);
            }
            Set<String> versions = store.versions(segment);
            if (inBoot || segment.first || users(segment).isEmpty()) {
                versions.forEach(name -> reasons.add("Another version of class " + name + " was compiled at run time, "
                        + "and it was defined or ran before the first test class or in what a shared context or a "
                        + "library can keep"));
            } else if (!versions.isEmpty()) {
                compiling.addAll(users(segment));
            }
            // A version is not the class of the project. Whoever ran it is listed as compiling, or the recording is uncertain.
            segment.entered.stream().mapToObj(store::method).filter(method -> !method.version()).forEach(method -> {
                String className = method.className();
                if (method.signature().equals(INITIALIZER)) {
                    initialized.add(className);
                }
                // JUnit creates the instance and the extensions of a test class just before it reports the start.
                boolean ownOfNext = segment.next != null && isOwn(className, segment.next);
                if (inBoot || (segment.first && !ownOfNext)) {
                    boot.computeIfAbsent(className, key -> new TreeSet<>()).add(method.signature());
                    causes.computeIfAbsent(!inBoot ? BEFORE : segment.boot ? segment.cause
                            : !segment.fresh.isEmpty() ? origin(segment.fresh.iterator().next()) : CALLBACKS,
                            key -> new HashSet<>()).add(className);
                }
                if (segment.next != null) {
                    tests.get(segment.next).add(className);
                }
                if (!ownOfNext) {
                    segment.tests.forEach(test -> tests.get(test).add(className));
                }
            });
        }
        return Map.ofEntries(
                Map.entry("schemaVersion", 2),
                Map.entry("task", task),
                Map.entry("complete", complete),
                Map.entry("uncertain", reasons),
                Map.entry("classes", store.digests()),
                Map.entry("boot", boot),
                Map.entry("initialized", initialized),
                Map.entry("tests", tests),
                Map.entry("contextTests", contextUsers),
                Map.entry("compilingTests", compiling),
                Map.entry("stats", Map.of(
                        "boots", boots,
                        "evictions", evictions,
                        "gapFlushes", gapFlushes,
                        "millis", (System.nanoTime() - startNanos) / 1_000_000)));
    }

    /** Ends the running segment and continues with the one for what is open now. */
    private void begin() {
        forgetKnown();
        resume();
    }

    /** The same after nothing but the begin or the end of a window of a callback or of an object. */
    private void toggle() {
        Segment segment = known[combination()];
        if (segment == null) {
            resume();
        } else {
            store.switchTo(segment, aside(), windows);
            running = segment;
        }
    }

    private void forgetKnown() {
        Arrays.fill(known, null);
        if (unguarded != null && windowOpen()) {
            store.asideEnds(unguarded);
        }
        unguarded = null;
    }

    /**
     * Where the hits of other threads belong that no open window can be waiting for: to the test class alone. A boot
     * is no such window. It takes long, starts what it likes, and the test class waits for it. It is not the segment
     * of the time without a window, because {@link #keepOthers} may need its hits.
     */
    private Segment aside() {
        if (!openBoots.isEmpty() || !windowOpen() || !windows.known()) {
            return null;
        }
        if (unguarded == null) {
            unguarded = segment(false, null, Set.of(), false, Set.of(), false, true);
        }
        return unguarded;
    }

    private int combination() {
        return (openCallbacks > 0 ? 1 : 0) | (openObjects > 0 ? 2 : 0);
    }

    private void resume() {
        // The boot of a context is no part of a test class; what a container makes later may be.
        boolean credited = openBoots.isEmpty();
        Set<String> containers = new HashSet<>(openKeeps);
        boolean callbacks = openCallbacks > 0;
        boolean object = openObjects > 0;
        boolean kept = !fresh.keySet().containsAll(containers);
        boolean boot = !credited || kept || object || (callbacks && callbackFromTheStart);
        Set<String> waiting = boot ? Set.of() : Set.copyOf(containers);
        boolean callbackCredit = !boot && callbacks;
        String cause = !boot ? null : !credited ? BOOTS : object ? OBJECTS : !kept ? CALLBACKS
                : origin(openKeeps.stream().filter(container -> !fresh.containsKey(container)).findFirst().orElseThrow());
        Set<String> openers = callbackCredit && !carriedCallbackOpeners.isEmpty()
                ? Set.copyOf(carriedCallbackOpeners) : Set.of();
        // Nothing says who else uses what an object keeps, so only what ran in the window tells that it was used.
        boolean usedIfEntered = credited && !kept && object;
        if (credited && kept) {
            // Also a test class that starts while the window is open.
            contextUsed();
        }
        Segment current = segment(boot, cause, waiting, callbackCredit, openers, usedIfEntered, false);
        store.switchTo(current, aside(), windows);
        running = current;
        known[combination()] = current;
        closing.forEach(store::close);
        closing.clear();
    }

    private Segment segment(boolean boot, String cause, Set<String> waiting, boolean callbackCredit, Set<String> openers,
            boolean usedIfEntered, boolean aside) {
        boolean credited = openBoots.isEmpty();
        boolean gap = credited && openTests.isEmpty();
        Set<String> tests = !credited ? Set.of()
                : !gap ? Set.copyOf(openTests.keySet()) : lastTest == null ? Set.of() : Set.of(lastTest);
        return reusable.computeIfAbsent(new Credit(boot, cause, gap, tests, waiting, callbackCredit,
                openers, usedIfEntered, aside), credit -> {
            Segment segment = segments.isEmpty() ? store.current() : new Segment();
            segment.boot = boot;
            segment.cause = cause;
            segment.callbacks = credit.callbacks;
            segment.callbackOpeners.addAll(credit.callbackOpeners);
            segment.usedIfEntered = usedIfEntered;
            segment.gap = gap;
            segment.first = gap && lastTest == null;
            segment.tests.addAll(tests);
            segment.fresh.addAll(waiting);
            waiting.forEach(container -> fresh.get(container).add(segment));
            segments.add(segment);
            if (gap) {
                openGaps.add(segment);
            }
            return segment;
        });
    }

    /** The segments of these credits get no more hits. {@link #begin} must follow. */
    private void forget(Predicate<Credit> credits) {
        forgetKnown();
        reusable.entrySet().removeIf(entry -> credits.test(entry.getKey()) && closing.add(entry.getValue()));
    }

    /** The fate of a container is known, and with it what its segments are. {@link #begin} must follow. */
    private void settle(String container, boolean kept) {
        forgetKnown();
        left.remove(container);
        if (freshForAll.remove(container) && kept) {
            // Spring never asks the factory of its error codes again. The constructor of a translator is in the boot set, and
            // its other methods are in the recording of each test class that runs them.
            if (!withOwnTranslators.contains(container)) {
                keptForAll.add(container);
            }
            contextTests.addAll(openTests.keySet());
        }
        String origin = origin(container);
        if (!kept) {
            made.remove(container);
        }
        for (Segment segment : fresh.remove(container)) {
            segment.fresh.remove(container);
            if (kept) {
                segment.boot = true;
                segment.cause = origin;
                segment.fresh.forEach(other -> {
                    fresh.get(other).remove(segment);
                    // The segment may have had hits of the other one.
                    if (objects.containsKey(other)) {
                        ranProjectCode.add(other);
                    }
                });
                segment.fresh.clear();
                contextTests.addAll(users(segment));
                contextUsedInGap |= openGaps.contains(segment);
            }
            if (segment.fresh.isEmpty()) {
                join(segment);
            }
        }
    }

    /** Many containers come and go in a test class. Their segments become one, so that their number stays small. */
    private void join(Segment segment) {
        reusable.values().remove(segment);
        boolean callbackCredit = !segment.boot && segment.callbacks;
        Segment same = segment.gap ? null
                : reusable.putIfAbsent(new Credit(segment.boot, segment.cause, false, Set.copyOf(segment.tests),
                        Set.of(), callbackCredit, callbackCredit ? Set.copyOf(segment.callbackOpeners) : Set.of(),
                        false, false),
                        segment);
        if (same != null) {
            store.merge(segment, same);
            same.doubts.addAll(segment.doubts);
            segments.remove(segment);
        }
        if (same != null || segment.gap) {
            closing.add(segment);
        }
    }

    private static Set<String> users(Segment segment) {
        Set<String> users = new TreeSet<>(segment.tests);
        if (segment.next != null) {
            users.add(segment.next);
        }
        return users;
    }

    private boolean isIdle() {
        return runningPlans == 0 && openTests.isEmpty() && openBoots.isEmpty();
    }

    /** @return a note for the build, or null */
    private String write(boolean complete) {
        return write(complete, new TreeMap<>());
    }

    private String write(boolean complete, Map<String, Set<String>> causes) {
        if (shard == null) {
            return null;
        }
        try {
            shard.write(ShardJson.write(toShard(complete, causes)));
            return null;
        } catch (Throwable e) {
            uncertain("The shard could not be written: " + Failures.text(e));
            String more = shard.invalidate();
            return "Test Gate: the shard could not be written: " + Failures.text(e)
                    + (more == null ? "" : System.lineSeparator() + more);
        }
    }

    private static boolean isOwn(String className, String testClass) {
        String own = testClass.replace('.', '/');
        return className.startsWith(own) && (className.length() == own.length() || className.charAt(own.length()) == '$');
    }
}
