package com.triumphinteractive.testgate.spring.graph;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the character references of HTML. Thymeleaf does so in attribute values and in inlined expressions before it
 * evaluates them. FreeMarker, Mustache, and GSP take the name of a template as it is written.
 */
final class CharacterReferences {

    private static final Pattern REFERENCE =
            Pattern.compile("&(?:#[xX]([0-9a-fA-F]+);?|#([0-9]+);?|([a-zA-Z][a-zA-Z0-9]*);?)");
    /** The only names that HTML accepts without a semicolon and that stand for an ASCII character. */
    private static final Pattern WITHOUT_SEMICOLON = Pattern.compile("(quot|QUOT|amp|AMP|lt|LT|gt|GT)(.*)");
    private static final Map<String, String> ASCII = new HashMap<>();

    static {
        // Every name in the HTML standard that stands for ASCII characters.
        String names = """
                " quot QUOT
                & amp AMP
                < lt LT
                > gt GT
                ' apos
                ! excl
                # num
                $ dollar
                % percnt
                ( lpar
                ) rpar
                * ast midast
                + plus
                , comma
                . period
                / sol
                : colon
                ; semi
                = equals
                ? quest
                @ commat
                [ lbrack lsqb
                \\ bsol
                ] rbrack rsqb
                ^ Hat
                _ UnderBar lowbar
                ` DiacriticalGrave grave
                fj fjlig
                { lbrace lcub
                | VerticalLine verbar vert
                } rbrace rcub""";
        for (String line : names.split("\n")) {
            String[] words = line.split(" ");
            for (int i = 1; i < words.length; i++) {
                ASCII.put(words[i], words[0]);
            }
        }
        ASCII.put("Tab", "\t");
        ASCII.put("NewLine", "\n");
    }

    private CharacterReferences() {
    }

    /** A reference whose character is not known here becomes {@link ViewPattern#WILDCARD}. */
    static String decode(String text) {
        return text.indexOf('&') < 0 ? text : REFERENCE.matcher(text)
                .replaceAll(reference -> Matcher.quoteReplacement(character(reference)));
    }

    private static String character(MatchResult reference) {
        if (reference.group(3) == null) {
            return reference.group(1) != null ? character(reference.group(1), 16) : character(reference.group(2), 10);
        }
        String name = reference.group(3);
        boolean complete = reference.group().endsWith(";");
        if (complete && ASCII.containsKey(name)) {
            return ASCII.get(name);
        }
        Matcher prefix = WITHOUT_SEMICOLON.matcher(name);
        if (prefix.matches()) {
            return ASCII.get(prefix.group(1)) + prefix.group(2) + (complete ? ";" : "");
        }
        return String.valueOf(ViewPattern.WILDCARD);
    }

    private static String character(String digits, int radix) {
        String significant = digits.replaceFirst("^0+", "");
        int code = significant.isEmpty() || significant.length() > 7 ? 0 : Integer.parseInt(significant, radix);
        // HTML replaces control characters and invalid numbers.
        boolean valid = code >= '\t' && code < 127 || code >= 160 && Character.isValidCodePoint(code)
                && Character.getType(code) != Character.SURROGATE;
        return valid ? Character.toString(code) : String.valueOf(ViewPattern.WILDCARD);
    }
}
