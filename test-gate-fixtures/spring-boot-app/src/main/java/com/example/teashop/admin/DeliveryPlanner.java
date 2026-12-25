package com.example.teashop.admin;

import java.util.concurrent.CompletableFuture;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class DeliveryPlanner {

    private final ObjectProvider<DeliverySlots> slots;

    public DeliveryPlanner(ObjectProvider<DeliverySlots> slots) {
        this.slots = slots;
    }

    /** Planned on another thread than the one that asks. */
    public CompletableFuture<String> plan(String tea) {
        return CompletableFuture.supplyAsync(() -> tea + " in the " + slots.getObject().first());
    }
}
