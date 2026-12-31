package com.example.nursery;

import com.example.nursery.catalog.DeliveryRule;
import com.example.nursery.catalog.OrderLimits;
import com.example.nursery.catalog.Plant;
import com.example.nursery.catalog.PriceCalculator;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

    private final PriceCalculator prices;
    private final List<DeliveryRule> rules;

    public OrderService(PriceCalculator prices, List<DeliveryRule> rules) {
        this.prices = prices;
        this.rules = rules;
    }

    public int total(Plant plant, int count) {
        if (count > OrderLimits.MOST_PLANTS) {
            throw new IllegalArgumentException("Too many plants");
        }
        return prices.total(plant, count);
    }

    public String delivery(Plant plant) {
        return rules.stream().filter(rule -> rule.matches(plant)).findFirst().orElseThrow().note();
    }
}
