package com.example.teashop.order;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Service;

import com.example.teashop.catalog.CatalogService;
import com.example.teashop.catalog.Tea;
import com.example.teashop.pricing.PriceCalculator;

@Service
public class OrderService {

    private static final int WHOLESALE_QUANTITY = 100;

    private final CatalogService catalog;
    private final PriceCalculator prices;
    private final AtomicInteger sequence = new AtomicInteger();

    public OrderService(CatalogService catalog, PriceCalculator prices) {
        this.catalog = catalog;
        this.prices = prices;
    }

    public Order place(OrderRequest request) {
        if (request.quantity() < 1) {
            throw new OrderRejectedException("Order at least one pack");
        }
        if (request.quantity() >= WHOLESALE_QUANTITY) {
            WholesaleCheck.check(request.quantity());
        }
        Tea tea = catalog.get(request.teaId());
        if (tea.stock() < request.quantity()) {
            throw new OrderRejectedException("Only " + tea.stock() + " packs of " + tea.name() + " left");
        }
        int total = prices.totalCents(tea.priceCents(), request.quantity(), request.loyalCustomer());
        return new Order(OrderNumbers.format(2030, sequence.incrementAndGet()), tea.name(), request.quantity(), total);
    }
}
