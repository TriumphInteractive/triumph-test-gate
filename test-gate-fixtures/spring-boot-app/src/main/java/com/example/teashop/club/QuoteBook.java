package com.example.teashop.club;

/** Read by {@link QuoteLoader}, after the cache already has its promise. */
final class QuoteBook {

    private QuoteBook() {
    }

    static String wishFor(String member) {
        return "Steep well, " + member;
    }
}
