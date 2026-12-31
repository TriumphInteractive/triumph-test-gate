package com.example.nursery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Finds the beans of the project catalog too, because their package is below this one. */
@SpringBootApplication
public class NurseryApplication {

    public static void main(String[] args) {
        SpringApplication.run(NurseryApplication.class, args);
    }
}
