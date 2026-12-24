package com.example.teashop.catalog;

/** @param priceCents price of 100 grams */
public record Tea(long id, String name, String kind, int priceCents, int stock) {

    public boolean soldOut() {
        return stock == 0;
    }
}
