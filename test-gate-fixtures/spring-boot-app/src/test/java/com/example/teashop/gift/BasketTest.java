package com.example.teashop.gift;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BasketTest {

    @Autowired
    MockMvc mvc;

    @Test
    void startsEachRequestWithANewBasket() throws Exception {
        mvc.perform(get("/basket?tea=Sencha")).andExpect(status().isOk())
                .andExpect(content().json("[\"a free sample\", \"Sencha\"]"));
        mvc.perform(get("/basket?tea=Assam&tea=Oolong")).andExpect(status().isOk())
                .andExpect(content().json("[\"a free sample\", \"Assam\", \"Oolong\"]"));
    }
}
