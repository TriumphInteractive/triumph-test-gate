package com.example.teashop.club;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

/** The wish that a member gets with the bill. It is looked up in the background, once for each member. */
@Component
public class ClubQuotes {

    private final AsyncLoadingCache<String, String> quotes = Caffeine.newBuilder().buildAsync(new QuoteLoader());

    public String quoteFor(String member) {
        return quotes.get(member).join();
    }
}
