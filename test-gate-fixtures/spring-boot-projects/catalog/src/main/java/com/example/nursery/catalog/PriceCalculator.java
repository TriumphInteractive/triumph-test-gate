package com.example.nursery.catalog;

import org.springframework.stereotype.Service;

@Service
public class PriceCalculator {

    /** Ten percent less from five plants on. */
    public int total(Plant plant, int count) {
        int cents = plant.cents() * count;
        return count >= 5 ? cents - cents / 10 : cents;
    }
}
