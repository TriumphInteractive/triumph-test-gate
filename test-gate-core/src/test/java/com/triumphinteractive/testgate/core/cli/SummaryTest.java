package com.triumphinteractive.testgate.core.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SummaryTest {

    @Test
    void shareIsRoundedToTheNearestTenth() {
        assertEquals("1 of 3 test classes (33.3%)", Summary.share(1, 3));
        assertEquals("2 of 3 test classes (66.7%)", Summary.share(2, 3));
        assertEquals("1 of 8 test classes (12.5%)", Summary.share(1, 8));
        assertEquals("1 of 16 test classes (6.3%)", Summary.share(1, 16));
        assertEquals("0 of 0 test classes (0.0%)", Summary.share(0, 0));
    }

    @Test
    void somethingNeverLooksLikeNothingNorLessThanAllLikeAll() {
        assertEquals("1 of 3000 test classes (0.1%)", Summary.share(1, 3000));
        assertEquals("2999 of 3000 test classes (99.9%)", Summary.share(2999, 3000));
        assertEquals("0 of 3000 test classes (0.0%)", Summary.share(0, 3000));
        assertEquals("3000 of 3000 test classes (100.0%)", Summary.share(3000, 3000));
    }

    @Test
    void oneIsSingular() {
        assertEquals("1 of 1 test class (100.0%)", Summary.share(1, 1));
        assertEquals("0 of 1 test class (0.0%)", Summary.share(0, 1));
        assertEquals("1 test class", Summary.number(1, "test class"));
        assertEquals("0 test classes", Summary.number(0, "test class"));
        assertEquals("2 files", Summary.number(2, "file"));
        assertEquals("1 edge", Summary.number(1, "edge"));
    }
}
