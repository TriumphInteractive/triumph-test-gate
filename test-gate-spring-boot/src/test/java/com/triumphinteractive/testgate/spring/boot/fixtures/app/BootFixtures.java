package com.triumphinteractive.testgate.spring.boot.fixtures.app;

import com.triumphinteractive.testgate.spring.boot.fixtures.Events;
import org.junit.jupiter.api.Test;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.test.context.ContextConfiguration;

@SpringBootConfiguration(proxyBeanMethods = false)
class App {

    App() {
        Events.add("create app");
    }

    @Bean
    ApplicationRunner warmUp() {
        return arguments -> Events.add("runner");
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        Events.add("ready");
    }
}

@SpringBootTest
class DetectedApp {
    @Test
    void a() {
        Events.add("DetectedApp.a");
    }
}

@SpringBootTest(classes = App.class)
class NamedApp {
    @Test
    void a() {
        Events.add("NamedApp.a");
    }
}

/** Configures nothing by itself, which Spring only accepts because Boot adds customizers. */
@SpringBootTest
@ContextConfiguration
class EmptyDeclarationApp {
    @Test
    void a() {
        Events.add("EmptyDeclarationApp.a");
    }
}

@SpringBootTest
class ConstructorInjectedApp {

    ConstructorInjectedApp(@org.springframework.beans.factory.annotation.Autowired App app) {
        Events.add("ConstructorInjectedApp.<init>");
    }

    @Test
    void a() {
        Events.add("ConstructorInjectedApp.a");
    }
}
