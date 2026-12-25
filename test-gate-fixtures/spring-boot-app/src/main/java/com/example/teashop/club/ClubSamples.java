package com.example.teashop.club;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

/**
 * How many samples of a tea are left. Whoever counts takes one, so the count is cached, unless the rules of the club
 * say that it is not worth keeping.
 */
@Component
public class ClubSamples {

    private final AtomicInteger counts = new AtomicInteger();

    @Cacheable(cacheNames = "samples", unless = "@clubRules.runsLow(#result)")
    public int left(String tea) {
        return 3 - counts.getAndIncrement();
    }
}
