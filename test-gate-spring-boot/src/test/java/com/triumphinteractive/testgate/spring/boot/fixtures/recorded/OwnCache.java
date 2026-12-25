package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import org.springframework.test.context.CacheAwareContextLoaderDelegate;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;
import org.springframework.test.context.cache.DefaultContextCache;
import org.springframework.test.context.support.DefaultTestContextBootstrapper;

/** A context cache of the project behind the delegate of Spring. */
public class OwnCache extends DefaultContextCache {

    /** Spring asks this after every test class. */
    @Override
    public boolean contains(MergedContextConfiguration key) {
        if (StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> frame.getClassName().startsWith("com.triumphinteractive.testgate.runtime.")))) {
            Asked.byTheRecorder();
        }
        return super.contains(key);
    }

    /** Entered only if the recorder asks the cache. */
    static final class Asked {

        private Asked() {
        }

        static void byTheRecorder() {
        }
    }

    static final class Bootstrapper extends DefaultTestContextBootstrapper {

        private static final CacheAwareContextLoaderDelegate DELEGATE =
                new DefaultCacheAwareContextLoaderDelegate(new OwnCache());

        @Override
        protected CacheAwareContextLoaderDelegate getCacheAwareContextLoaderDelegate() {
            return DELEGATE;
        }
    }
}
