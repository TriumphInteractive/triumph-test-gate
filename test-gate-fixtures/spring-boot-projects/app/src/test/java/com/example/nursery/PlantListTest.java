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
class PlantListTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void showsEveryPlantWithItsLabel() throws Exception {
        mvc.perform(get("/plants")).andExpect(content().string(containsString("Lady fern (60 cm)")))
                .andExpect(content().string(containsString("English oak (250 cm)")));
    }
}
