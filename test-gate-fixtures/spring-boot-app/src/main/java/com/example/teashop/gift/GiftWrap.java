package com.example.teashop.gift;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** A new one for each parcel, because it remembers what it wraps. */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class GiftWrap {

    private final List<String> teas = new ArrayList<>();
    private final String ribbon;

    public GiftWrap() {
        ribbon = "red";
    }

    public GiftWrap add(String tea) {
        teas.add(tea);
        return this;
    }

    public String describe() {
        return String.join(" and ", teas) + " with a " + ribbon + " ribbon";
    }
}
