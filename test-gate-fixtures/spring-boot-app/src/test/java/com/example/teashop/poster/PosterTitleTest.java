package com.example.teashop.poster;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PosterTitleTest {

    @Test
    void namesTheTeaOfTheWeek() {
        assertEquals("Tea of the week", Posters.poster().title());
    }
}
