package com.example.nursery.catalog;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(3)
public class ParcelDelivery implements DeliveryRule {

    @Override
    public boolean matches(Plant plant) {
        return true;
    }

    @Override
    public String way() {
        return "parcel";
    }
}
