package com.example.teashop.poster;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Only for those who ask for posters: the shop application runs without this profile. */
@Configuration(proxyBeanMethods = false)
@Profile("poster")
public class PosterConfiguration {

    @Bean
    Poster poster() {
        return new Poster("Tea of the week", "Open daily");
    }
}
