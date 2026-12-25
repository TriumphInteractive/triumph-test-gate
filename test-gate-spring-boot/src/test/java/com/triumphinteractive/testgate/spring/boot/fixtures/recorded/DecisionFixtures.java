package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/** Stands for the code that makes what a cache gets. Each method is entered once, by the test class that comes first. */
final class Decision {

    private Decision() {
    }

    static String vetoed() {
        return "vetoed";
    }

    static String put() {
        return "put";
    }

    static String both() {
        return "both";
    }

    static String synced() {
        return "synced";
    }

    static String later() {
        return "later";
    }

    static String reactive() {
        return "reactive";
    }
}

/** Stands for the code of a method that only evicts. */
final class Body {

    private Body() {
    }

    static void evicted() {
    }
}

/**
 * The bean that the expressions of the cache annotations ask. Spring asks a condition before it looks into the cache,
 * so every caller enters it. It asks a veto and the key of a written entry only when it writes.
 */
class Rule {

    public boolean wanted(String name) {
        return !name.isEmpty();
    }

    public boolean skip(String result) {
        return result.isEmpty();
    }

    public boolean putWanted(String name) {
        return !name.isEmpty();
    }

    public String writeKey(String result) {
        return "key of " + result;
    }

    public boolean skipFirst(String result) {
        return result.isEmpty();
    }

    public boolean skipSecond(String result) {
        return result.isEmpty();
    }

    public boolean syncWanted(String name) {
        return !name.isEmpty();
    }

    public boolean evictWanted(String name) {
        return !name.isEmpty();
    }

    public String evictKey(String name) {
        return "key of " + name;
    }
}

interface Decisions {

    String vetoed(String name);

    String put(String name);

    String both(String name);

    String synced(String name);

    CompletableFuture<String> later(String name);

    void evict(String name);
}

class OwnDecisions implements Decisions {

    /** Opens when the method with the future has returned, so that its value is made after that. */
    static final CountDownLatch RETURNED = new CountDownLatch(1);

    @Override
    @Cacheable(cacheNames = "decided", condition = "@rule.wanted(#a0)", unless = "@rule.skip(#result)")
    public String vetoed(String name) {
        return Decision.vetoed();
    }

    @Override
    @CachePut(cacheNames = "decided", condition = "@rule.putWanted(#a0)", key = "@rule.writeKey(#result)")
    public String put(String name) {
        return Decision.put();
    }

    @Override
    @Caching(cacheable = {
            @Cacheable(cacheNames = "decided", unless = "@rule.skipFirst(#result)"),
            @Cacheable(cacheNames = "other", unless = "@rule.skipSecond(#result)")})
    public String both(String name) {
        return Decision.both();
    }

    @Override
    @Cacheable(cacheNames = "synced", sync = true, condition = "@rule.syncWanted(#a0)")
    public String synced(String name) {
        return Decision.synced();
    }

    @Override
    @Cacheable("later")
    public CompletableFuture<String> later(String name) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RETURNED.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Decision.later();
        });
    }

    @Override
    @CacheEvict(cacheNames = "other", condition = "@rule.evictWanted(#a0)", key = "@rule.evictKey(#a0)")
    public void evict(String name) {
        Body.evicted();
    }
}

@Configuration
@EnableCaching
class DecisionConfiguration {

    @Bean
    CacheManager cacheManager() {
        return new ConcurrentMapCacheManager("decided", "other", "synced", "later", "streams", "futures");
    }

    @Bean
    Rule rule() {
        return new Rule();
    }

    @Bean
    OwnDecisions decisions() {
        return new OwnDecisions();
    }

    @Bean
    OwnStreams streams() {
        return new OwnStreams();
    }
}

@SpringJUnitConfig(DecisionConfiguration.class)
class DecisionFirstRecorded {

    @Autowired
    Decisions decisions;

    @Test
    void test() throws Exception {
        assertEquals("vetoed", decisions.vetoed("v"));
        assertEquals("put", decisions.put("p"));
        assertEquals("both", decisions.both("b"));
        assertEquals("synced", decisions.synced("s"));
        CompletableFuture<String> later = decisions.later("l");
        OwnDecisions.RETURNED.countDown();
        assertEquals("later", later.get(1, TimeUnit.MINUTES));
        decisions.evict("e");
    }
}

@SpringJUnitConfig(DecisionConfiguration.class)
class DecisionSecondRecorded {

    @Autowired
    Decisions decisions;

    @Test
    void test() throws Exception {
        assertEquals("vetoed", decisions.vetoed("v"));
        assertEquals("both", decisions.both("b"));
        assertEquals("synced", decisions.synced("s"));
        assertEquals("later", decisions.later("l").get(1, TimeUnit.MINUTES));
    }
}

interface Streams {

    Mono<String> reactive(String name);

    CompletableFuture<String> own(String name);
}

/** A future of the project: asking it whether it is complete would run its code. */
class OwnFuture extends CompletableFuture<String> {
}

class OwnStreams implements Streams {

    @Override
    @Cacheable("streams")
    public Mono<String> reactive(String name) {
        return Mono.fromSupplier(Decision::reactive);
    }

    @Override
    @Cacheable("futures")
    public CompletableFuture<String> own(String name) {
        OwnFuture future = new OwnFuture();
        future.complete("own");
        return future;
    }
}

@SpringJUnitConfig(DecisionConfiguration.class)
class StreamRecorded {

    @Autowired
    Streams streams;

    @Test
    void test() throws Exception {
        assertEquals("reactive", streams.reactive("r").block());
        assertEquals("own", streams.own("o").get(1, TimeUnit.MINUTES));
    }
}
