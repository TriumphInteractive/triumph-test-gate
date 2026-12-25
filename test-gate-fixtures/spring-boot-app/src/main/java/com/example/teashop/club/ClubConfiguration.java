package com.example.teashop.club;

import org.springframework.beans.factory.config.CustomScopeConfigurer;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.support.SimpleThreadScope;

@Configuration(proxyBeanMethods = false)
@EnableCaching
public class ClubConfiguration {

    @Bean
    CacheManager cacheManager() {
        return new ConcurrentMapCacheManager("rates", "samples");
    }

    @Bean
    static CustomScopeConfigurer shiftScope() {
        CustomScopeConfigurer scopes = new CustomScopeConfigurer();
        scopes.addScope("shift", new SimpleThreadScope());
        return scopes;
    }

    /** One offer for each thread that serves requests. It stays for as long as the thread does. */
    @Bean
    @Scope("shift")
    Offer offer() {
        return new Offer("Oolong");
    }
}
