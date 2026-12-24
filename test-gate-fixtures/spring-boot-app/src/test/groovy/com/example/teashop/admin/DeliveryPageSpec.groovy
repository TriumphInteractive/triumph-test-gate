package com.example.teashop.admin

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import spock.lang.Specification

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content

/** Needs a fresh context, whatever ran before, and leaves a used one behind. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class DeliveryPageSpec extends Specification {

    @Autowired
    MockMvc mvc

    @Autowired
    DeliveryLog log

    @DirtiesContext
    def "the keeper records a delivery"() {
        given:
        def keeper = user('keeper').roles('KEEPER')

        when:
        mvc.perform(post('/admin/deliveries').param('text', 'two crates').with(keeper))
                .andExpect(content().string('1'))

        then:
        mvc.perform(get('/admin/deliveries').with(keeper)).andExpect(content().json('["two crates"]'))
        log.entries() == ['two crates']
    }
}
