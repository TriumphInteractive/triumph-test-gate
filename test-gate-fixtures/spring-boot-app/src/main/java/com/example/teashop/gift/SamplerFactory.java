package com.example.teashop.gift;

import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Packs a new sampler for each caller. Spring keeps neither the sampler nor this factory. */
@Component("sampler")
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class SamplerFactory implements FactoryBean<Sampler> {

    @Override
    public Sampler getObject() {
        return new Sampler(3);
    }

    @Override
    public Class<?> getObjectType() {
        return Sampler.class;
    }
}
