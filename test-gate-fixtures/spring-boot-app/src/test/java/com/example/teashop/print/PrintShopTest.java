package com.example.teashop.print;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PrintShopTest {

    @Test
    void printsALabelForEachTea() {
        assertEquals(List.of("Sencha on A7", "Assam on A7"), PrintShop.print("Sencha", "Assam"));
    }
}
