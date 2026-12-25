package com.example.teashop.shop;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration(proxyBeanMethods = false)
public class LabelConfiguration {

    /** Created when the first label is printed. Whoever prints later gets the same format and does not come here. */
    @Bean
    @Lazy
    DecimalFormat labelPrice() {
        return new DecimalFormat("0.00 'a pack'", DecimalFormatSymbols.getInstance(Locale.ROOT));
    }
}
