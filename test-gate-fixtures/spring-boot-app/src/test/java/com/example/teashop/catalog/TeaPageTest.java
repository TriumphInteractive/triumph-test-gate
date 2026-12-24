package com.example.teashop.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TeaPageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void showsPriceAndBrewingInstructions() throws Exception {
        mvc.perform(get("/teas/3")).andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>Silver Needle - Tea Shop</title>")))
                .andExpect(content().string(containsString("<p class=\"price\">EUR 24.00</p>")))
                .andExpect(content().string(containsString("3 min at 80 C")));
    }
}
