package com.triumphinteractive.testgate.grails;

/**
 * Name of a view, template, layout, controller, or tag as far as it is known without running the application.
 *
 * @param text    the whole name, or the fixed part in front of the first expression
 * @param dynamic the name continues with something that is only known at run time
 */
record Name(String text, boolean dynamic) {

    static final Name ANY = new Name("", true);

    static Name literal(String text) {
        return new Name(text, false);
    }

    /**
     * This name as a path that a page looks up. The unknown part can contain {@code ..}, so the fixed part of
     * {@code /shared/${name}} does not limit where it leads.
     */
    Name lookedUp() {
        return dynamic ? ANY : this;
    }

    /** Text of a string literal or an attribute, in which {@code $} or <code>&lt;%</code> starts an expression. */
    static Name of(String text) {
        int dollar = text.indexOf('$');
        int scriptlet = text.indexOf("<%");
        int start = dollar < 0 ? scriptlet : scriptlet < 0 ? dollar : Math.min(dollar, scriptlet);
        return start < 0 ? literal(text) : new Name(text.substring(0, start), true);
    }
}
