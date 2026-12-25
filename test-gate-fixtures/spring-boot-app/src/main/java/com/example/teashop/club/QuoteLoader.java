package com.example.teashop.club;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import com.github.benmanes.caffeine.cache.AsyncCacheLoader;
import org.springframework.stereotype.Component;

/**
 * Promises a wish and returns at once. The cache keeps the promise, and the book is read later, on another thread, when
 * this method has long returned.
 */
@Component
class QuoteLoader implements AsyncCacheLoader<String, String> {

    @Override
    public CompletableFuture<String> asyncLoad(String member, Executor executor) {
        return CompletableFuture.supplyAsync(() -> QuoteBook.wishFor(member),
                CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS, executor));
    }
}
