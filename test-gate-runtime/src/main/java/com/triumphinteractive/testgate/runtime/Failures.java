package com.triumphinteractive.testgate.runtime;

/** Describes what was thrown, for the reasons of an uncertain recording. */
final class Failures {

    private Failures() {
    }

    /**
     * The text of an exception of the JDK. One of any other class is named by its class alone: its text is code of
     * somebody else, for example of a class loader of the application that the recorder has asked for a class file.
     */
    static String text(Throwable e) {
        ClassLoader loader = e.getClass().getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader() ? e.toString() : e.getClass().getName();
    }
}
