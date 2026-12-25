package com.example.teashop.print;

import org.springframework.context.annotation.Bean;

/** The beans of the print shop. No annotation makes the shop application find this class. */
class PrintShopBeans {

    @Bean
    Paper paper() {
        return new Paper("A7");
    }
}
