package com.example.teashop.pricing;

import org.springframework.stereotype.Component;

@Component
public class BulkDiscount implements DiscountPolicy {

    @Override
    public int percent(int quantity, boolean loyalCustomer) {
        return quantity >= Discounts.BULK_QUANTITY ? Discounts.BULK_PERCENT : 0;
    }
}
