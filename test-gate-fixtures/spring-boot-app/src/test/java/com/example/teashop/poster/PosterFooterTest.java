package com.example.teashop.poster;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PosterFooterTest {

    @Test
    void saysWhenTheShopIsOpen() {
        assertEquals("Open daily", Posters.poster().footer());
    }
}
