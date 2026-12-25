package com.triumphinteractive.testgate.spring.boot.fixtures;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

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

    /** Has no life cycle. Spring creates a lazy {@link Part} with its context all the same, to start it. */
    public static final class Plain {

        public Plain(String name) {
            add("create " + name);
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

    /** Has a bean that is created when a test asks for it first. */
    @Configuration(proxyBeanMethods = false)
    public static class Late {
        @Bean
        Part four() {
            return new Part("4");
        }

        @Bean
        @Lazy
        Plain late() {
            return new Plain("late");
        }
    }

    /** Has a factory bean that makes a new object for everybody who asks. */
    @Configuration(proxyBeanMethods = false)
    public static class Each {
        @Bean
        FactoryBean<Plain> each() {
            return new FactoryBean<>() {
                @Override
                public Plain getObject() {
                    return new Plain("each");
                }

                @Override
                public Class<?> getObjectType() {
                    return Plain.class;
                }

                @Override
                public boolean isSingleton() {
                    return false;
                }
            };
        }
    }

    /** Has a lazy bean that starts a context of its own, which has a lazy bean too. */
    @Configuration(proxyBeanMethods = false)
    public static class Nesting {
        @Bean
        @Lazy
        Inner inner() {
            add("create inner");
            return new Inner();
        }
    }

    public static final class Inner implements DisposableBean {

        private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Deep.class);

        public Plain deep() {
            return context.getBean(Plain.class);
        }

        @Override
        public void destroy() {
            context.close();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Deep {
        @Bean
        @Lazy
        Plain deep() {
            return new Plain("deep");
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
