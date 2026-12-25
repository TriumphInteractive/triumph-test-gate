package com.example.teashop.club;

import java.util.function.Supplier;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;

/**
 * What members save, behind an interface of the JDK. The result is cached, so only the first caller comes here.
 */
@Component("clubRate")
public class ClubRate implements Supplier<Integer> {

    @Override
    @Cacheable("rates")
    public Integer get() {
        return 5;
    }
}
