package com.example.teashop.pricing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PriceTagTest {

    @Test
    void padsCents() {
        assertEquals("EUR 12.05", new PriceTag(1205).toString());
    }
}
