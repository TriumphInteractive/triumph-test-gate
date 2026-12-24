package com.triumphinteractive.testgate.core.verify;

import java.util.Set;

final class CapturableNames {

    private CapturableNames() {
    }

    /** Reflection and annotations like {@code @MethodSource("a.B#rows()")} refer to members by string. */
    static void addLiteral(Set<String> names, String literal) {
        names.add(literal);
        String member = literal.substring(literal.lastIndexOf('#') + 1);
        int parenthesis = member.indexOf('(');
        names.add(parenthesis < 0 ? member : member.substring(0, parenthesis));
    }

    static boolean isIdentifier(String name) {
        return !name.isEmpty() && Character.isJavaIdentifierStart(name.charAt(0))
                && name.chars().allMatch(Character::isJavaIdentifierPart);
    }
}
