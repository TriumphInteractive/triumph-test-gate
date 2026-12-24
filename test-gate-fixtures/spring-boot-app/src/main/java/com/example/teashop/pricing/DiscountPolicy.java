package com.example.teashop.pricing;

public interface DiscountPolicy {

    /** @return discount in percent */
    int percent(int quantity, boolean loyalCustomer);
}
