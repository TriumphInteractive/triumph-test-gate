package com.example.teashop.pricing;

import org.springframework.stereotype.Component;

@Component
public class LoyaltyDiscount implements DiscountPolicy {

    @Override
    public int percent(int quantity, boolean loyalCustomer) {
        return loyalCustomer ? Discounts.LOYALTY_PERCENT : 0;
    }
}
