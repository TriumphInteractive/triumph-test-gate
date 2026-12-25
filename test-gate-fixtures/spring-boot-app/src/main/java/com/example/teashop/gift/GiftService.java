package com.example.teashop.gift;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class GiftService {

    private final ObjectProvider<GiftWrap> wraps;
    private final ObjectProvider<Blend> houseBlend;
    private final ObjectProvider<Sampler> samplers;

    public GiftService(ObjectProvider<GiftWrap> wraps, ObjectProvider<Blend> houseBlend, ObjectProvider<Sampler> samplers) {
        this.wraps = wraps;
        this.houseBlend = houseBlend;
        this.samplers = samplers;
    }

    public String parcel(String... teas) {
        GiftWrap wrap = wraps.getObject();
        for (String tea : teas) {
            wrap.add(tea);
        }
        return wrap.describe();
    }

    public String blend() {
        Blend blend = houseBlend.getObject();
        return blend.name() + ": " + String.join(", ", blend.teas());
    }

    public Sampler sampler() {
        return samplers.getObject();
    }
}
