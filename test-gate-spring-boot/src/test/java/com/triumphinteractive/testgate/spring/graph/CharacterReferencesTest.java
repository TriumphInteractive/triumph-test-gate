package com.triumphinteractive.testgate.spring.graph;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CharacterReferencesTest {

    /** {@code *} stands for a character that is not known. */
    @ParameterizedTest
    @CsvSource(delimiter = ' ', quoteCharacter = '\u0002', textBlock = """
            a&#47;b a/b
            a&#47b a/b
            a&#x2F;b a/b
            &#X2f; /
            &#0000000047; /
            &sol;&period;&lowbar;&bsol; /._\\
            &#126;&lcub;&rbrace; ~{}
            &quot;&#39;&apos; "''
            &fjlig; fj
            &#228; \u00e4
            &quotx "x
            &amp;#47; &#47;
            &amp#47; &#47;
            &ampsol; &sol;
            &solb *
            &uuml; *
            &#0; *
            &#133; *
            &#xD800; *
            &#99999999999; *
            a&&b a&*
            a&-b a&-b
            """)
    void decodesOnce(String text, String expected) {
        assertEquals(expected, CharacterReferences.decode(text).replace(ViewPattern.WILDCARD, '*'));
    }
}
