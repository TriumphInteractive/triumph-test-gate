package com.example.nursery.catalog;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration
public class CatalogConfiguration {

    @Bean
    SeasonCalendar seasonCalendar() {
        return new SeasonCalendar();
    }

    /** Made by the first request that needs it. */
    @Bean
    @Lazy
    GiftCards giftCards() {
        return new GiftCards("With love");
    }
}
