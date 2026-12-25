package com.example.teashop.shop;

import java.text.DecimalFormat;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class LabelPrinter {

    private final ObjectProvider<DecimalFormat> price;

    public LabelPrinter(ObjectProvider<DecimalFormat> price) {
        this.price = price;
    }

    public String label(String tea, int cents) {
        return tea + ": " + price.getObject().format(cents / 100.0);
    }
}
