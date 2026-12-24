package com.example.teashop.catalog;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.teashop.security.SecurityConfiguration;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/** A web slice: its context has no database and no real service. */
@Import(SecurityConfiguration.class)
@WebMvcTest(CatalogController.class)
class CatalogControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    CatalogService catalog;

    @Test
    void passesTheFilterOn() throws Exception {
        Tea tea = new Tea(7, "Keemun", "black", 900, 3);
        when(catalog.browse("black")).thenReturn(List.of(tea));

        mvc.perform(get("/teas").param("kind", "black"))
                .andExpect(view().name("catalog/list"))
                .andExpect(model().attribute("teas", List.of(tea)))
                .andExpect(model().attribute("filter", "black"));
    }
}
