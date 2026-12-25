package com.example.teashop.gift;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

@SpringBootTest
@AutoConfigureMockMvc
class GiftServiceTest {

    @Autowired
    GiftService gifts;

    @Test
    void wrapsEachParcelOnItsOwn() {
        assertEquals("Sencha and Assam with a red ribbon", gifts.parcel("Sencha", "Assam"));
        assertEquals("Oolong with a red ribbon", gifts.parcel("Oolong"));
    }

    @Test
    void packsANewSamplerForEachCaller() {
        assertEquals(3, gifts.sampler().cups());
        assertNotSame(gifts.sampler(), gifts.sampler());
    }
}
