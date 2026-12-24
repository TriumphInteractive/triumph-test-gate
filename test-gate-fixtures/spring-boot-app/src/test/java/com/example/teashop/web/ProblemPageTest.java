package com.example.teashop.web;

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
class ProblemPageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void unknownTeasLeadToAPage() throws Exception {
        mvc.perform(get("/teas/99")).andExpect(status().isNotFound())
                .andExpect(content().string(containsString("<h1>Nothing here</h1>")))
                .andExpect(content().string(containsString("No tea with number 99")));
    }
}
