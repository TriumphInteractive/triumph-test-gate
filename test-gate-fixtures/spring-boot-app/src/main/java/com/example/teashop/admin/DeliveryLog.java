package com.example.teashop.admin;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/** Keeps state in memory, so tests that write to it have to discard the application context. */
@Component
public class DeliveryLog {

    private final List<String> entries = new ArrayList<>();

    public synchronized int record(String delivery) {
        entries.add(delivery.strip());
        return entries.size();
    }

    public synchronized List<String> entries() {
        return List.copyOf(entries);
    }
}
