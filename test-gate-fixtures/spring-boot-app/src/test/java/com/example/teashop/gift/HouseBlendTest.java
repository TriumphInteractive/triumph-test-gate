package com.example.teashop.gift;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
class HouseBlendTest {

    @Autowired
    GiftService gifts;

    @Test
    void namesTheTeasOfTheBlend() {
        assertEquals("House blend: Assam, Ceylon", gifts.blend());
    }
}
