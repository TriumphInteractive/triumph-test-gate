package com.example.teashop.report;

import java.util.List;
import java.util.stream.Collectors;

import com.example.teashop.catalog.Tea;

public final class StockReport {

    private final List<Tea> teas;

    public StockReport(List<Tea> teas) {
        this.teas = List.copyOf(teas);
    }

    public int totalPacks() {
        return teas.stream().mapToInt(Tea::stock).sum();
    }

    public String soldOut() {
        return teas.stream().filter(Tea::soldOut).map(Tea::name).collect(Collectors.joining(", "));
    }
}
