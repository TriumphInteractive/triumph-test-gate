package com.example.teashop.club;

import com.github.benmanes.caffeine.cache.AsyncCacheLoader;
import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

/**
 * The wish that a member gets with the bill. It is looked up in the background, once for each member. The loader is
 * a bean, so nothing here names its class.
 */
@Component
public class ClubQuotes {

    private final AsyncLoadingCache<String, String> quotes;

    public ClubQuotes(AsyncCacheLoader<String, String> loader) {
        this.quotes = Caffeine.newBuilder().buildAsync(loader);
    }

    public String quoteFor(String member) {
        return quotes.get(member).join();
    }
}
