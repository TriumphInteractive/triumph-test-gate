package com.example.teashop.shop;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("wholesale")
class WholesaleProfileTest {

    @Autowired
    Greeting greeting;

    @Test
    void opensEarlier() {
        assertEquals("Grace welcomes you from 6", greeting.text());
    }
}
