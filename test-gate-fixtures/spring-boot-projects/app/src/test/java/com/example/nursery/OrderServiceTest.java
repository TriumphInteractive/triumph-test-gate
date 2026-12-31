package com.example.nursery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.nursery.catalog.ParcelDelivery;
import com.example.nursery.catalog.Plant;
import com.example.nursery.catalog.PriceCalculator;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderServiceTest {

    private final OrderService orders = new OrderService(new PriceCalculator(), List.of(new ParcelDelivery()));
    private final Plant fern = new Plant("FERN", "Lady fern", 1000, 60);

    @Test
    void fivePlantsCostLess() {
        assertEquals(4000, orders.total(fern, 4));
        assertEquals(4500, orders.total(fern, 5));
    }

    @Test
    void namesTheDelivery() {
        assertEquals("Delivered by parcel", orders.delivery(fern));
    }
}
