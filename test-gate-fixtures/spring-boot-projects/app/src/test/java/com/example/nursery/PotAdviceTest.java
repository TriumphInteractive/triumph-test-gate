package com.example.nursery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.nursery.catalog.Plant;
import com.example.nursery.catalog.PotAdvice;
import org.junit.jupiter.api.Test;

class PotAdviceTest {

    @Test
    void tallPlantsNeedMoreSoil() {
        assertEquals("12 liters", new PotAdvice().advise(new Plant("OAK", "English oak", 4900, 250)));
    }
}
