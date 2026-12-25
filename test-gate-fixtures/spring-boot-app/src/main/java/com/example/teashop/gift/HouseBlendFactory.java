package com.example.teashop.gift;

import java.util.List;

import org.springframework.beans.factory.FactoryBean;
import org.springframework.stereotype.Component;

/** Mixes the blend of the house once, when the first customer asks for it. Everybody after that gets the same blend. */
@Component("houseBlend")
public class HouseBlendFactory implements FactoryBean<Blend> {

    @Override
    public Blend getObject() {
        return new Blend("House blend", List.of("Assam", "Ceylon"));
    }

    @Override
    public Class<?> getObjectType() {
        return Blend.class;
    }
}
