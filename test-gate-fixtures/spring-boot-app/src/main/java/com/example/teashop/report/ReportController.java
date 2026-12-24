package com.example.teashop.report;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.teashop.catalog.TeaRepository;

@RestController
public class ReportController {

    private final TeaRepository teas;

    public ReportController(TeaRepository teas) {
        this.teas = teas;
    }

    /** Computed on another thread than the one that handles the request. */
    @GetMapping("/reports/stock")
    public CompletableFuture<Map<String, Object>> stock() {
        return CompletableFuture.supplyAsync(() -> {
            StockReport report = new StockReport(teas.findAll());
            return Map.of("packs", report.totalPacks(), "soldOut", report.soldOut());
        });
    }
}
