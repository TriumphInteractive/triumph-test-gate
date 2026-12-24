package com.triumphinteractive.testgate.spring.boot.fixtures;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What happened, in order. Written by contexts, tests, and the recorder of the harness. */
public final class Events {

    public static final List<String> LOG = new CopyOnWriteArrayList<>();

    private Events() {
    }

    public static void add(String event) {
        LOG.add(event);
    }

    /** A bean that reports every phase of its life. */
    public static final class Part implements SmartLifecycle, DisposableBean {

        private final String name;
        private boolean running;

        public Part(String name) {
            this.name = name;
            add("create " + name);
        }

        @Override
        public void start() {
            running = true;
            add("start " + name);
        }

        @Override
        public void stop() {
            running = false;
            add("stop " + name);
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public void destroy() {
            add("destroy " + name);
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class One {
        @Bean
        Part one() {
            return new Part("1");
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class Two {
        @Bean
        Part two() {
            return new Part("2");
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class Three {
        @Bean
        Part three() {
            return new Part("3");
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class Broken {
        @Bean
        Part broken() {
            add("create broken");
            throw new IllegalStateException("broken on purpose");
        }
    }

    /** Needs something that a test extension starts first. */
    @Configuration(proxyBeanMethods = false)
    public static class NeedsResource {

        public static volatile boolean resourceUp;

        @Bean
        Part needy() {
            if (!resourceUp) {
                throw new IllegalStateException("The context was loaded before its resource was started");
            }
            return new Part("needy");
        }
    }
}
