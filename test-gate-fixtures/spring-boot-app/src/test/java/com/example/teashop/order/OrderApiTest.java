package com.example.teashop.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class OrderApiTest {

    @Autowired
    MockMvc mvc;

    @Test
    void placesAnOrder() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content("""
                        {"teaId": 1, "quantity": 10, "loyalCustomer": true}
                        """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(matchesPattern("T2030-\\d{5}")))
                .andExpect(jsonPath("$.tea").value("Sencha"))
                .andExpect(jsonPath("$.totalCents").value(7225));
    }

    @Test
    void explainsARejection() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content("""
                        {"teaId": 3, "quantity": 6, "loyalCustomer": false}
                        """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.problem").value("Only 5 packs of Silver Needle left"));
    }
}
