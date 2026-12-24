package com.example.teashop.shop;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
class GreetingTest {

    @Autowired
    Greeting greeting;

    @Test
    void usesTheConfiguredOwner() {
        assertEquals("Ada welcomes you from 9", greeting.text());
    }
}
