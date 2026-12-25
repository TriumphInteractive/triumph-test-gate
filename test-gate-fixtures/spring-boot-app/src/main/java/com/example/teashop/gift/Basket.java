package com.example.teashop.gift;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Lives as long as one request. */
@Component
@RequestScope
public class Basket {

    private final List<String> teas = new ArrayList<>();

    public Basket() {
        teas.add("a free sample");
    }

    public void add(String tea) {
        teas.add(tea);
    }

    public List<String> teas() {
        return List.copyOf(teas);
    }
}
