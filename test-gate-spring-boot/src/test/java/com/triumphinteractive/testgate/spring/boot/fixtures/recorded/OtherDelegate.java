package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.invoke.MethodHandles;

import org.junit.jupiter.api.Test;

import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.CacheAwareContextLoaderDelegate;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.support.DefaultTestContextBootstrapper;

/** Shares no code with the delegate of Spring, and gets defined in ways that hide its name or the class itself. */
public class OtherDelegate implements CacheAwareContextLoaderDelegate {

    private GenericApplicationContext cached;

    @Override
    public boolean isContextLoaded(MergedContextConfiguration configuration) {
        Asked.whetherLoaded();
        return cached != null;
    }

    /** Entered only if somebody asks the delegate. Spring does not, for a test without listeners. Public for the copy of the delegate. */
    public static final class Asked {

        private Asked() {
        }

        public static void whetherLoaded() {
        }
    }

    @Override
    public ApplicationContext loadContext(MergedContextConfiguration configuration) {
        if (cached == null) {
            cached = new GenericApplicationContext();
            cached.getBeanFactory().registerSingleton("startup", startup());
            cached.refresh();
        }
        return cached;
    }

    private static String startup() {
        return "ready";
    }

    @Override
    public void closeContext(MergedContextConfiguration configuration, HierarchyMode mode) {
        if (cached != null) {
            cached.close();
            cached = null;
        }
    }

    abstract static class Bootstrapper extends DefaultTestContextBootstrapper {

        @Override
        protected CacheAwareContextLoaderDelegate getCacheAwareContextLoaderDelegate() {
            try (var resource = OtherDelegate.class.getResourceAsStream("OtherDelegate.class")) {
                return (CacheAwareContextLoaderDelegate) define(resource.readAllBytes()).getConstructor().newInstance();
            }
            catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        abstract Class<?> define(byte[] bytes) throws Exception;
    }

    static final class Unnamed extends Bootstrapper {

        @Override
        Class<?> define(byte[] bytes) {
            return new ClassLoader(OtherDelegate.class.getClassLoader()) {
                Class<?> define() {
                    return defineClass(null, bytes, 0, bytes.length);
                }
            }.define();
        }
    }

    /** The JVM shows hidden classes to no agent. */
    static final class Hidden extends Bootstrapper {

        @Override
        Class<?> define(byte[] bytes) throws Exception {
            return MethodHandles.lookup().defineHiddenClass(bytes, false).lookupClass();
        }
    }

    static void useContext(Class<?> test) {
        assertEquals("ready", new TestContextManager(test).getTestContext().getApplicationContext().getBean(String.class));
    }
}

@BootstrapWith(OtherDelegate.Unnamed.class)
class UnnamedDelegateRecorded {

    @Test
    void a() {
        OtherDelegate.useContext(getClass());
    }
}

@BootstrapWith(OtherDelegate.Hidden.class)
class HiddenDelegateRecorded {

    @Test
    void a() {
        OtherDelegate.useContext(getClass());
    }
}
