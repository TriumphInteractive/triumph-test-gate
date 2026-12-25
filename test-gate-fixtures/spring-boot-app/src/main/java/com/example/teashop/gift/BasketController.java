package com.example.teashop.gift;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BasketController {

    private final Basket basket;

    public BasketController(Basket basket) {
        this.basket = basket;
    }

    @GetMapping("/basket")
    public List<String> basket(@RequestParam List<String> tea) {
        tea.forEach(basket::add);
        return basket.teas();
    }
}
