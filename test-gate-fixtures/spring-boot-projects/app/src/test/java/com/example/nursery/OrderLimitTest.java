package com.example.nursery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.nursery.catalog.Plant;
import com.example.nursery.catalog.PriceCalculator;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderLimitTest {

    private final OrderService orders = new OrderService(new PriceCalculator(), List.of());
    private final Plant fern = new Plant("FERN", "Lady fern", 1000, 60);

    @Test
    void twelvePlantsAreTheMost() {
        assertEquals(10800, orders.total(fern, 12));
        assertThrows(IllegalArgumentException.class, () -> orders.total(fern, 13));
    }
}
