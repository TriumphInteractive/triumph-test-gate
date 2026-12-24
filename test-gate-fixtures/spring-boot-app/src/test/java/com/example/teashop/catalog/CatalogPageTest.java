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
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogPageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void listsTeasThatAreInStock() throws Exception {
        mvc.perform(get("/teas")).andExpect(status().isOk()).andExpect(view().name("catalog/list"))
                .andExpect(content().string(containsString("Showing all")))
                .andExpect(content().string(containsString("<h1>Our teas</h1>")))
                .andExpect(content().string(containsString("<a href=\"/teas/2\">Assam</a>")))
                .andExpect(content().string(not(containsString("Dragon Well"))));
    }

    @Test
    void marksTeasThatAreAlmostGone() throws Exception {
        mvc.perform(get("/teas").param("kind", "white"))
                .andExpect(content().string(containsString("Showing white")))
                .andExpect(content().string(containsString("almost gone")));
        mvc.perform(get("/teas").param("kind", "black"))
                .andExpect(content().string(not(containsString("almost gone"))));
    }
}
