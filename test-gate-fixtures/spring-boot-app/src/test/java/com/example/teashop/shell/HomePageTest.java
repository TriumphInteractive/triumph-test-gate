package com.example.teashop.shell;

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
class HomePageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void servesTheShellThatWasRenderedAtStartup() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>Welcome - Tea Shop</title>")))
                .andExpect(content().string(containsString("<h1>Leaves, not bags</h1>")))
                .andExpect(content().string(containsString("<a href=\"/teas\">Teas</a>")))
                .andExpect(content().string(containsString("Freshly brewed")));
    }

    @Test
    void servesOpeningHours() throws Exception {
        mvc.perform(get("/opening-hours.txt")).andExpect(content().string(containsString("Monday to Friday")));
    }
}
