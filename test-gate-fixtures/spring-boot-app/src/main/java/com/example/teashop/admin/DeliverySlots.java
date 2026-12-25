package com.example.teashop.admin;

import java.util.List;

public record DeliverySlots(List<String> names) {

    public String first() {
        return names.get(0);
    }
}
