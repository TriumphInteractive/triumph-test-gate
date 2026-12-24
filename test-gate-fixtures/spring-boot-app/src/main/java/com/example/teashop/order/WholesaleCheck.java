package com.example.teashop.order;

/** Applies to large orders. No test sees this method return: the only one that enters it expects the exception. */
final class WholesaleCheck {

    private WholesaleCheck() {
    }

    static void check(int quantity) {
        Limits.rejectAbove(quantity, 500);
    }
}
