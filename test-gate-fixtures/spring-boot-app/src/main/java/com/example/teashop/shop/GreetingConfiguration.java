package com.example.teashop.shop;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ShopSettings.class)
public class GreetingConfiguration {

    /** The class does not exist. Adding it switches to the other greeting, although no code refers to it. */
    private static final String FESTIVAL = "com.example.teashop.festival.TeaFestival";

    @Bean
    @ConditionalOnMissingClass(FESTIVAL)
    Greeting everydayGreeting(ShopSettings settings) {
        return new Greeting(settings.owner() + " welcomes you from " + settings.openingHour());
    }

    @Bean
    @ConditionalOnClass(name = FESTIVAL)
    Greeting festivalGreeting() {
        return new Greeting("Join the tea festival");
    }
}
