package com.example.teashop.shop;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@AutoConfigureMockMvc
class WindowLabelTest {

    @Autowired
    LabelPrinter printer;

    @Test
    void printsThePrice() {
        assertEquals("Assam: 12.00 a pack", printer.label("Assam", 1200));
    }
}
