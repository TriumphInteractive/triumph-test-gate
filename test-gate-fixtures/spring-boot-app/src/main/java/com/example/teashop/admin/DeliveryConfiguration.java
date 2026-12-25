package com.example.teashop.admin;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration(proxyBeanMethods = false)
public class DeliveryConfiguration {

    /** Made when the first delivery is planned, on the thread that plans it. */
    @Bean
    @Lazy
    DeliverySlots deliverySlots() {
        return new DeliverySlots(List.of("morning", "evening"));
    }
}
