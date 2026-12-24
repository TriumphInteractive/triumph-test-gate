package com.example.teashop.order;

public record Order(String number, String tea, int quantity, int totalCents) {
}
