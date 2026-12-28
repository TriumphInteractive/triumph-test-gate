package sample

import groovy.transform.CompileStatic

/** The compiler writes methods named call into these closures, which override those of groovy.lang.Closure. */
@CompileStatic
class StaticClosures {

    static List<Integer> doubled(List<Integer> numbers) {
        numbers.collect { Integer number -> number * 2 }
    }

    static Object run(Closure<?> work) {
        work.call()
    }

    static Object text() {
        run { 'text' }
    }

    /** Written by hand: a library may know it by its own type. */
    static class OwnClosure extends Closure<Object> {

        OwnClosure() {
            super(StaticClosures)
        }

        @Override
        Object call() {
            'own'
        }
    }
}
