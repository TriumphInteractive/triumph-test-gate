package com.example.teashop.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AccessTest {

    @Autowired
    MockMvc mvc;

    @Test
    void onlyTheKeeperSeesDeliveries() throws Exception {
        mvc.perform(get("/admin/deliveries")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/deliveries").with(user("guest").roles("GUEST"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/deliveries").with(user("keeper").roles("KEEPER"))).andExpect(status().isOk());
    }

    @Test
    void everybodySeesTeas() throws Exception {
        mvc.perform(get("/teas")).andExpect(status().isOk());
    }
}
