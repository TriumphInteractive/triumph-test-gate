package com.example.teashop.pricing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LoyaltyDiscountTest {

    @Test
    void onlyForLoyalCustomers() {
        assertEquals(5, new LoyaltyDiscount().percent(1, true));
        assertEquals(0, new LoyaltyDiscount().percent(1, false));
    }
}
