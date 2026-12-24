package com.example.teashop.pricing;

import java.util.List;

import org.springframework.stereotype.Component;

@Component
public class PriceCalculator {

    private final List<DiscountPolicy> policies;

    public PriceCalculator(List<DiscountPolicy> policies) {
        this.policies = policies;
    }

    /** Only the best discount counts. */
    public int totalCents(int unitCents, int quantity, boolean loyalCustomer) {
        int percent = policies.stream().mapToInt(policy -> policy.percent(quantity, loyalCustomer)).max().orElse(0);
        return Rounding.percentOf(unitCents * quantity, 100 - percent);
    }
}
