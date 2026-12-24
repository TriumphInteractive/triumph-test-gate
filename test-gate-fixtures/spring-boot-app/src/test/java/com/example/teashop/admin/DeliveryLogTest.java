package com.example.teashop.admin;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Every test method expects an empty log. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DeliveryLogTest {

    @Autowired
    DeliveryLog log;

    @Test
    void countsFromOne() {
        assertEquals(1, log.record("ten boxes"));
        assertEquals(2, log.record("a kettle"));
    }

    @Test
    void trimsEntries() {
        log.record("  one box ");
        assertEquals(List.of("one box"), log.entries());
    }
}
