package com.example.teashop.shop;

import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TastingPageTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TastingController controller;

    @Test
    void showsDayAndSeats() throws Exception {
        assertTrue(AopUtils.isCglibProxy(controller));
        mvc.perform(get("/tastings")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Tasting on Friday")))
                .andExpect(content().string(containsString("<span>6</span> seats")));
    }
}
