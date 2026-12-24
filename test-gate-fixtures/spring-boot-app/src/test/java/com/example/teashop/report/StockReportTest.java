package com.example.teashop.report;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.teashop.catalog.Tea;

import static org.junit.jupiter.api.Assertions.assertEquals;


class StockReportTest {

    @Test
    void namesEverythingThatIsSoldOut() {
        StockReport report = new StockReport(List.of(new Tea(1, "A", "green", 1, 0), new Tea(2, "B", "green", 1, 4),
                new Tea(3, "C", "green", 1, 0)));

        assertEquals("A, C", report.soldOut());
        assertEquals(4, report.totalPacks());
    }
}
