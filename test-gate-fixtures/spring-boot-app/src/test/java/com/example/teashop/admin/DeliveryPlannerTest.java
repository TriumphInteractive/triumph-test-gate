package com.example.teashop.admin;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
class DeliveryPlannerTest {

    @Autowired
    DeliveryPlanner planner;

    @Test
    void plansTheFirstSlot() throws Exception {
        assertEquals("Sencha in the morning", planner.plan("Sencha").get(30, TimeUnit.SECONDS));
    }
}
