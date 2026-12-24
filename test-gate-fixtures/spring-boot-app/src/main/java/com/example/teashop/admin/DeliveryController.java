package com.example.teashop.admin;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/deliveries")
public class DeliveryController {

    private final DeliveryLog log;

    public DeliveryController(DeliveryLog log) {
        this.log = log;
    }

    @PostMapping
    public int add(@RequestParam String text) {
        return log.record(text);
    }

    @GetMapping
    public List<String> all() {
        return log.entries();
    }
}
