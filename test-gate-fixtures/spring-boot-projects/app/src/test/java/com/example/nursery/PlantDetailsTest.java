package com.example.nursery;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class PlantDetailsTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void showsTheCardWithCareAndDelivery() throws Exception {
        mvc.perform(get("/plants/oak")).andExpect(content().string(containsString("Grows to <span>250</span> cm")))
                .andExpect(content().string(containsString("once a week")))
                .andExpect(content().string(containsString("Delivered by van")));
    }
}
