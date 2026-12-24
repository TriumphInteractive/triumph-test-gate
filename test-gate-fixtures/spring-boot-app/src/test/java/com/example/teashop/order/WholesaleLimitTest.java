package com.example.teashop.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class WholesaleLimitTest {

    @Autowired
    MockMvc mvc;

    @Test
    void refusesOrdersThatEmptyTheShop() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content("""
                        {"teaId": 2, "quantity": 600, "loyalCustomer": false}
                        """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.problem").value("At most 500 packs per order"));
    }
}
