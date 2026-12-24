package com.triumphinteractive.testgate.grails;

/** The naming rules of {@code grails.util.GrailsNameUtils} that artefacts depend on. */
final class GrailsNames {

    private GrailsNames() {
    }

    /** {@code OrderService} to {@code orderService}; {@code URLService} stays as it is. */
    static String propertyName(String shortName) {
        if (shortName.isEmpty() || shortName.length() > 1
                && Character.isUpperCase(shortName.charAt(0)) && Character.isUpperCase(shortName.charAt(1))) {
            return shortName;
        }
        return Character.toLowerCase(shortName.charAt(0)) + shortName.substring(1);
    }

    /** {@code a/b/OrderController} to {@code order} for the suffix {@code Controller}. */
    static String logicalName(String internalName, String suffix) {
        String shortName = shortName(internalName);
        return propertyName(shortName.endsWith(suffix)
                ? shortName.substring(0, shortName.length() - suffix.length()) : shortName);
    }

    static String shortName(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    /** The class itself for a class that is not nested, or its outermost class by name. */
    static String topLevel(String internalName) {
        int dollar = internalName.indexOf('$', internalName.lastIndexOf('/') + 2);
        return dollar < 0 ? internalName : internalName.substring(0, dollar);
    }
}
