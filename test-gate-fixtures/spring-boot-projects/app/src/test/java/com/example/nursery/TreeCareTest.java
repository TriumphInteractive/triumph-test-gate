package com.example.nursery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.nursery.catalog.CareGuide;
import com.example.nursery.catalog.Plant;
import com.example.nursery.catalog.TreeCareGuide;
import org.junit.jupiter.api.Test;

class TreeCareTest {

    @Test
    void treesNeedSun() {
        CareGuide guide = new TreeCareGuide();
        assertEquals("full sun", guide.light(new Plant("OAK", "English oak", 4900, 250)));
    }
}
