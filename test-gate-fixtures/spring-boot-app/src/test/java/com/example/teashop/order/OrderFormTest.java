package com.example.teashop.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;

@SpringBootTest
@AutoConfigureMockMvc
class OrderFormTest {

    @Autowired
    MockMvc mvc;

    @Test
    void offersTeasInStock() throws Exception {
        mvc.perform(get("/orders/new").param("quantity", "3")).andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"quantity\" min=\"1\" value=\"3\"")))
                .andExpect(content().string(containsString("<option value=\"5\">Gunpowder</option>")))
                .andExpect(content().string(not(containsString("Dragon Well"))));
    }

    @Test
    void neverSuggestsLessThanOne() throws Exception {
        mvc.perform(get("/orders/new").param("quantity", "-4"))
                .andExpect(content().string(containsString("value=\"1\"")));
    }

    @Test
    void redirectsToTheForm() throws Exception {
        mvc.perform(get("/orders")).andExpect(redirectedUrlPattern("/orders/new*"));
    }
}
