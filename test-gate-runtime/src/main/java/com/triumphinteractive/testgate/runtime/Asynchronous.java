package com.triumphinteractive.testgate.runtime;

import java.util.Set;
import java.util.concurrent.Future;

/**
 * Tells the objects whose value may be made after the method that returned them has ended: futures, publishers, and what
 * Kotlin returns for a call that is suspended. A type that is missing here is not seen.
 */
final class Asynchronous {

    static final Set<String> TYPES = Set.of(
            "java.util.concurrent.Future",
            "java.util.concurrent.CompletionStage",
            "java.util.concurrent.Flow$Publisher",
            "org.reactivestreams.Publisher",
            "kotlinx.coroutines.Job",
            "kotlinx.coroutines.flow.Flow",
            "kotlin.coroutines.intrinsics.CoroutineSingletons",
            "io.reactivex.rxjava3.core.ObservableSource",
            "io.reactivex.rxjava3.core.SingleSource",
            "io.reactivex.rxjava3.core.MaybeSource",
            "io.reactivex.rxjava3.core.CompletableSource",
            "io.reactivex.ObservableSource",
            "io.reactivex.SingleSource",
            "io.reactivex.MaybeSource",
            "io.reactivex.CompletableSource",
            "io.smallrye.mutiny.Uni",
            "scala.concurrent.Future");

    private static final ClassValue<String> TYPE = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            Class<?> found = Supertypes.find(type, TYPES);
            return found == null ? "" : found.getName();
        }
    };

    private Asynchronous() {
    }

    /** The name of the asynchronous type that the class of an object has, or null. */
    static String typeOf(Object object) {
        String type = TYPE.get(object.getClass());
        return type.isEmpty() ? null : type;
    }

    /** Whether nothing can follow: a future of the JDK that says that it is done. No other object is asked. */
    static boolean isComplete(Object object) {
        try {
            return object instanceof Future<?> future && object.getClass().getClassLoader() == null && future.isDone();
        } catch (UnsupportedOperationException e) {
            // A stage that hides its future.
            return false;
        }
    }

    /** The name of a class, without the part that differs from run to run. */
    static String className(Class<?> type) {
        String name = type.getName();
        return type.isHidden() && name.indexOf('/') > 0 ? name.substring(0, name.indexOf('/')) : name;
    }
}
