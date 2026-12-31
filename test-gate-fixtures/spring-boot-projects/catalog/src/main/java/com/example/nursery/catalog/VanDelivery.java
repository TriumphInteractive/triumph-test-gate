package com.example.nursery.catalog;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(2)
public class VanDelivery implements DeliveryRule {

    @Override
    public boolean matches(Plant plant) {
        return plant.height() > 100;
    }

    @Override
    public String way() {
        return "van";
    }
}
