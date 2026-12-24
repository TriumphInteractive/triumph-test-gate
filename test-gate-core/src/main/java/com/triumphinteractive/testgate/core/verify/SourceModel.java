package com.triumphinteractive.testgate.core.verify;

import java.util.List;
import java.util.Set;

/**
 * The declarations of one source file.
 *
 * @param rest  shape of everything outside of imports and types
 * @param names identifiers and string literals an added declaration could capture
 */
record SourceModel<N>(String rest, List<TypeModel<N>> types, Set<String> names) {

    /**
     * @param header shape of the declaration without its members
     */
    record TypeModel<N>(String name, String header, List<MemberModel<N>> members, N node) {
    }

    /**
     * @param label how reasons call the member, for example {@code feature 'adds'}
     * @param key   identifies the member among its siblings; the same for two members only if they are interchangeable
     * @param shape complete structure of the member; the header alone for a type
     * @param type  the members of a nested type, otherwise {@code null}
     */
    record MemberModel<N>(String label, String key, String shape, TypeModel<N> type, N node) {
    }
}
