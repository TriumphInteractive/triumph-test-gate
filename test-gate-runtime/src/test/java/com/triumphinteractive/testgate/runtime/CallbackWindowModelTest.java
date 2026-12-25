package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Random orders of test classes, boots, callback windows that outlive them, and hits, against the real
 * {@link RecorderState}. A callback window is a token that some thread or some future holds open. The seeds are fixed,
 * so a failure names a run that fails again.
 *
 * <p>Safety: a hit while a token is open must be in the boot set if a class that ran when one of the open tokens was
 * opened is a context user at the end (a token from before the first test class or from a boot always counts, one
 * opened between two test classes counts for the class before it), or if the class that runs at the hit (both
 * neighbors between two test classes) is one.
 *
 * <p>Precision: a hit with no token open must not be in the boot set, unless it ran before the first test class or in
 * a boot. A hit with a token open must not be either, if no test class that ran since the last moment without an open
 * token uses a context, and none of the tokens since then is from before the first test class: what is carried ends
 * with the last token.
 */
class CallbackWindowModelTest {

    private static final int RUNS = 12_000;

    /** @param always opened before the first test class or while a context booted */
    private record Token(Set<String> openers, boolean always) {
    }

    /**
     * @param owners  the openers of the tokens that were open
     * @param always  one of those tokens always counts
     * @param guarded a token was open
     * @param free    no test class had run yet, or a context booted
     * @param runners the test class that ran, or the neighbors of the gap; the later neighbor is added when it starts
     * @param since   the test classes that ran, or were the last one, since no token was open
     * @param early   a token since then is from before the first test class
     */
    private record Hit(String method, Set<String> owners, boolean always, boolean guarded, boolean free,
            Set<String> runners, Set<String> since, boolean early) {
    }

    @Test
    void aHitWhileACallbackWindowIsOpenIsInTheBootSetIfAnOpenerOrARunnerUsesAContext() {
        List<String> failures = new ArrayList<>();
        int hits = 0;
        int mustBeInBoot = 0;
        int mustNotBeInBoot = 0;
        int guardedAndNotInBoot = 0;
        for (int seed = 1; seed <= RUNS; seed++) {
            StringBuilder log = new StringBuilder();
            RecorderState state = new RecorderState(":test", null);
            List<Hit> made = play(new Random(seed), state, log);
            Map<String, Object> shard = state.toShard(true);
            Map<?, ?> boot = (Map<?, ?>) shard.get("boot");
            Set<?> users = (Set<?>) shard.get("contextTests");
            assertEquals(Set.of(), shard.get("uncertain"), () -> "seed " + log);
            for (Hit hit : made) {
                hits++;
                boolean inBoot = boot.containsKey(hit.method);
                boolean counts = hit.always || hit.owners.stream().anyMatch(users::contains)
                        || hit.runners.stream().anyMatch(users::contains);
                if (hit.guarded && counts) {
                    mustBeInBoot++;
                    if (!inBoot) {
                        failures.add("Missing in the boot set, seed " + seed + ": " + hit + ", users " + users + "\n  "
                                + log);
                    }
                } else if (!hit.guarded && !hit.free) {
                    mustNotBeInBoot++;
                    if (inBoot) {
                        failures.add("In the boot set without a window, seed " + seed + ": " + hit + ", users " + users
                                + "\n  " + log);
                    }
                } else if (hit.guarded && !hit.free && !hit.early && hit.since.stream().noneMatch(users::contains)) {
                    guardedAndNotInBoot++;
                    if (inBoot) {
                        failures.add("In the boot set without a user of a context, seed " + seed + ": " + hit
                                + ", users " + users + "\n  " + log);
                    }
                }
            }
        }

        assertEquals(List.of(), failures.stream().limit(5).toList(), failures.size() + " failures");
        // The runs reach both statements, and not only a few times.
        assertTrue(hits > 50_000 && mustBeInBoot > 5_000 && mustNotBeInBoot > 5_000 && guardedAndNotInBoot > 1_000,
                hits + " hits, " + mustBeInBoot + " that must be in the boot set, " + mustNotBeInBoot + " that must "
                        + "not without a window, " + guardedAndNotInBoot + " that must not in one");
    }

    private static List<Hit> play(Random random, RecorderState state, StringBuilder log) {
        TestGateRecorder recorder = new TestGateRecorder(state);
        List<Token> open = new ArrayList<>();
        List<Hit> made = new ArrayList<>();
        List<Hit> inGap = new ArrayList<>();
        Set<String> since = new HashSet<>();
        boolean early = false;
        String running = null;
        String last = null;
        String booting = null;
        int classes = 0;
        int steps = 10 + random.nextInt(50);
        for (int step = 0; step < steps; step++) {
            int what = random.nextInt(100);
            if (what < 14 && running == null) {
                running = "t.C" + classes++;
                if (!open.isEmpty()) {
                    since.add(running);
                }
                recorder.testStarted(running);
                log.append("start ").append(running).append("; ");
                // A hit between two test classes also belongs to the later one.
                for (Hit hit : inGap) {
                    hit.runners.add(running);
                }
                inGap.clear();
            } else if (what < 28 && running != null && booting == null) {
                recorder.testFinished(running);
                log.append("end ").append(running).append("; ");
                last = running;
                running = null;
            } else if (what < 36 && running != null) {
                recorder.contextUsed();
                log.append("uses; ");
            } else if (what < 42 && running != null && booting == null) {
                // As a load of a context does it: the test class uses the context that boots.
                booting = "load-" + step;
                recorder.contextUsed();
                recorder.bootStarted(booting);
                log.append("boot; ");
            } else if (what < 48 && booting != null) {
                recorder.bootFinished(booting);
                booting = null;
                log.append("booted; ");
            } else if (what < 62) {
                Set<String> openers = new HashSet<>();
                if (running != null) {
                    openers.add(running);
                } else if (last != null) {
                    openers.add(last);
                }
                boolean always = booting != null || running == null && last == null;
                recorder.keepStarted(BootRecorder.CALLBACKS);
                open.add(new Token(openers, always));
                since.addAll(openers);
                early |= running == null && last == null;
                log.append("open").append(openers).append(always ? "!" : "").append("; ");
            } else if (what < 76 && !open.isEmpty()) {
                open.remove(random.nextInt(open.size()));
                if (open.isEmpty()) {
                    since.clear();
                    early = false;
                }
                recorder.keepFinished(BootRecorder.CALLBACKS);
                log.append("close; ");
            } else {
                String method = "h/M" + made.size();
                MethodEntry.hit(state.store().register(method, "digest", List.of("run()V"), false).get("run()V"));
                log.append("hit ").append(method).append("; ");
                Set<String> owners = new HashSet<>();
                boolean always = false;
                for (Token token : open) {
                    owners.addAll(token.openers);
                    always |= token.always;
                }
                Set<String> runners = new HashSet<>();
                if (running != null) {
                    runners.add(running);
                } else if (last != null) {
                    runners.add(last);
                }
                Hit hit = new Hit(method, owners, always, !open.isEmpty(), booting != null || running == null
                        && last == null, runners, new HashSet<>(since), early);
                made.add(hit);
                if (running == null) {
                    inGap.add(hit);
                }
            }
        }
        if (booting != null) {
            recorder.bootFinished(booting);
        }
        if (running != null) {
            recorder.testFinished(running);
        }
        for (int i = open.size(); i > 0; i--) {
            recorder.keepFinished(BootRecorder.CALLBACKS);
        }
        return made;
    }
}
