package com.example.teashop.shop;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("shop")
public record ShopSettings(String owner, int openingHour) {
}
