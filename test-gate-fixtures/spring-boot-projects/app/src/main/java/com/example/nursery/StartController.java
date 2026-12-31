package com.example.nursery;

import com.example.nursery.catalog.GiftCards;
import com.example.nursery.catalog.SeasonCalendar;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StartController {

    private final SeasonCalendar calendar;
    private final ObjectProvider<GiftCards> cards;

    public StartController(SeasonCalendar calendar, ObjectProvider<GiftCards> cards) {
        this.calendar = calendar;
        this.cards = cards;
    }

    @GetMapping("/")
    public String start() {
        return calendar.banner();
    }

    @GetMapping("/gift/{name}")
    public String gift(@PathVariable String name) {
        return cards.getObject().text(name);
    }
}
