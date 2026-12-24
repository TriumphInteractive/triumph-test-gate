package com.triumphinteractive.testgate.spring.boot;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.cache.ContextCache.PauseMode;

/**
 * Follows Spring's context cache from the outside.
 *
 * <p>Spring stays the authority on what is cached. The mirror adds what Spring does not tell: whether a hit will restart
 * the context or pause others, which contexts an LRU eviction should close, and whether a load is a reboot. It learns
 * about removed contexts by looking at whether they are still active, so a wrong prediction corrects itself.
 */
final class ContextCacheMirror {

    record Statistics(int boots, int reboots, int evictions, int failures, int disagreements) {
    }

    private static final class Entry {

        private final WeakReference<ApplicationContext> context;
        private final Set<Class<?>> users = new HashSet<>();

        private Entry(ApplicationContext context) {
            this.context = new WeakReference<>(context);
        }

        private boolean closed() {
            ApplicationContext current = context.get();
            return current == null || current instanceof ConfigurableApplicationContext c && !c.isActive();
        }

        private boolean paused() {
            for (ApplicationContext c = context.get(); c != null; c = c.getParent()) {
                if (c instanceof ConfigurableApplicationContext configurable && !configurable.isRunning()) {
                    return true;
                }
            }
            return false;
        }
    }

    private final int maxSize;
    private final PauseMode pauseMode;
    /** In LRU order, eldest first. */
    private final Map<MergedContextConfiguration, Entry> entries = new LinkedHashMap<>();
    private final Map<MergedContextConfiguration, String> ids = new HashMap<>();
    private final Set<MergedContextConfiguration> booted = new HashSet<>();
    private final Set<MergedContextConfiguration> detected = new HashSet<>();
    private Set<MergedContextConfiguration> predictedEvictions = Set.of();
    private boolean suspicious;
    private int boots;
    private int reboots;
    private int evictions;
    private int failures;
    private int disagreements;

    ContextCacheMirror(int maxSize, PauseMode pauseMode) {
        this.maxSize = maxSize;
        this.pauseMode = pauseMode;
    }

    /** A readable name that is the same for each boot of the same configuration. */
    synchronized String id(MergedContextConfiguration key) {
        return ids.computeIfAbsent(key, k -> "context-" + (ids.size() + 1));
    }

    /** Whether using this cached context can run application code, or the mirror is not sure that it cannot. */
    synchronized boolean hitNeedsWindow(MergedContextConfiguration key) {
        Entry entry = entries.get(key);
        if (entry == null || entry.closed()) {
            return true;
        }
        return suspicious || pauseMode != PauseMode.NEVER && (entry.paused() || !pausedBySwitchTo(key).isEmpty());
    }

    /** Call before a load, so that the evictions can be compared with the prediction. */
    synchronized void loading(MergedContextConfiguration key) {
        forgetClosed();
        if (entries.remove(key) != null) {
            disagreements++;
        }
        List<MergedContextConfiguration> simulated = new ArrayList<>(entries.keySet());
        simulateLoad(simulated, key);
        predictedEvictions = new HashSet<>(entries.keySet());
        simulated.forEach(predictedEvictions::remove);
    }

    /** The context exists, but its refresh has not run yet. */
    synchronized void created(MergedContextConfiguration key, ApplicationContext context, boolean outsideWindow) {
        Entry entry = new Entry(context);
        entries.remove(key);
        // Not refreshed means not active, so everything else that is inactive was evicted by this load.
        evictions += forgetClosed();
        entries.put(key, entry);
        boots++;
        if (!booted.add(key)) {
            reboots++;
        }
        if (outsideWindow) {
            detected.add(key);
        }
        else {
            detected.remove(key);
        }
    }

    synchronized void loaded(MergedContextConfiguration key, ApplicationContext context, Class<?> user, boolean hit) {
        if (hit && !entries.containsKey(key)) {
            disagreements++;
            entries.put(key, new Entry(context));
        }
        if (!entries.containsKey(key)) {
            // The customizer did not run: a loader or a @ContextCustomizerFactories declaration without it.
            created(key, context, false);
        }
        for (MergedContextConfiguration predicted : predictedEvictions) {
            if (entries.containsKey(predicted)) {
                disagreements++;
            }
        }
        predictedEvictions = Set.of();
        suspicious = false;
        used(key, user);
    }

    /** After a failed start nobody knows how far Spring got: the next hit counts as a possible boot. */
    synchronized void failed(MergedContextConfiguration key) {
        predictedEvictions = Set.of();
        failures++;
        suspicious = true;
        forgetClosed();
    }

    synchronized void used(MergedContextConfiguration key, Class<?> user) {
        pausedBySwitchTo(key).forEach(this::touch);
        for (MergedContextConfiguration k = key; k != null; k = k.getParent()) {
            Entry entry = entries.get(k);
            if (entry != null) {
                entry.users.add(user);
            }
        }
        touch(key);
    }

    /** The class is done with its context; Spring asks the cache for it and then for its parents one more time. */
    synchronized void released(MergedContextConfiguration key, Class<?> user) {
        for (MergedContextConfiguration k = key; k != null; k = k.getParent()) {
            Entry entry = entries.get(k);
            if (entry != null) {
                entry.users.remove(user);
                touch(k);
            }
        }
    }

    /** Whether the latest load of this context was noticed only while it was running. */
    synchronized boolean wasDetected(MergedContextConfiguration key) {
        return detected.contains(key);
    }

    synchronized int forgetClosed() {
        int before = entries.size();
        entries.values().removeIf(Entry::closed);
        return before - entries.size();
    }

    synchronized Statistics statistics() {
        return new Statistics(boots, reboots, evictions, failures, disagreements);
    }

    private List<MergedContextConfiguration> pausedBySwitchTo(MergedContextConfiguration key) {
        if (pauseMode != PauseMode.ON_CONTEXT_SWITCH) {
            return List.of();
        }
        Set<MergedContextConfiguration> own = new HashSet<>();
        for (MergedContextConfiguration k = key; k != null; k = k.getParent()) {
            own.add(k);
        }
        List<MergedContextConfiguration> paused = new ArrayList<>();
        entries.forEach((k, entry) -> {
            if (entry.users.isEmpty() && !own.contains(k)
                    && entry.context.get() instanceof ConfigurableApplicationContext c && c.isRunning()) {
                paused.add(k);
            }
        });
        return paused;
    }

    private void touch(MergedContextConfiguration key) {
        Entry entry = entries.remove(key);
        if (entry != null) {
            entries.put(key, entry);
        }
    }

    private void simulateLoad(List<MergedContextConfiguration> cache, MergedContextConfiguration key) {
        if (cache.remove(key)) {
            cache.add(key);
            return;
        }
        if (cache.size() >= maxSize) {
            MergedContextConfiguration eldest = cache.get(0);
            for (Iterator<MergedContextConfiguration> i = cache.iterator(); i.hasNext();) {
                if (isSelfOrDescendant(i.next(), eldest)) {
                    i.remove();
                }
            }
        }
        if (key.getParent() != null) {
            simulateLoad(cache, key.getParent());
        }
        cache.add(key);
    }

    private static boolean isSelfOrDescendant(MergedContextConfiguration candidate, MergedContextConfiguration ancestor) {
        for (MergedContextConfiguration k = candidate; k != null; k = k.getParent()) {
            if (k.equals(ancestor)) {
                return true;
            }
        }
        return false;
    }
}
