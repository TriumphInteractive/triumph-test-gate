package com.triumphinteractive.testgate.core.selection;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import com.triumphinteractive.testgate.core.json.JsonException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;

/** Reads a JSON object whose members are all required and all known. Every violation is a {@link JsonException}. */
public final class StrictObject {

    private final String name;
    private final Map<String, Object> remaining;

    public StrictObject(Object value, String name) {
        this.name = name;
        this.remaining = new TreeMap<>(CanonicalJson.object(value, name));
    }

    public Object take(String member) {
        if (!remaining.containsKey(member)) {
            throw new JsonException("Missing member '" + member + "' in '" + name + "'");
        }
        return remaining.remove(member);
    }

    /** Also a member that is {@code null}. */
    public boolean has(String member) {
        return remaining.containsKey(member);
    }

    /** @return {@code null} also if the member is absent */
    public Object takeOptional(String member) {
        return remaining.remove(member);
    }

    /** Only an absent member gets the default. An explicit null still has to pass validation. */
    public Object takeOrDefault(String member, Object fallback) {
        return remaining.containsKey(member) ? take(member) : fallback;
    }

    public void schemaVersion(int expected) {
        long version = CanonicalJson.number(take("schemaVersion"), "schemaVersion");
        if (version != expected) {
            throw new JsonException("Unsupported schemaVersion " + version + " in '" + name + "'");
        }
    }

    public String string(String member) {
        return CanonicalJson.string(take(member), member);
    }

    public String nullableString(String member) {
        Object value = take(member);
        return value == null ? null : CanonicalJson.string(value, member);
    }

    public boolean bool(String member) {
        return CanonicalJson.bool(take(member), member);
    }

    public int integer(String member) {
        long value = CanonicalJson.number(take(member), member);
        if (value != (int) value) {
            throw new JsonException("'" + member + "' is out of range");
        }
        return (int) value;
    }

    public List<String> strings(String member) {
        return List.copyOf(CanonicalJson.strings(take(member), member));
    }

    public SortedSet<String> set(String member) {
        return new TreeSet<>(strings(member));
    }

    public StrictObject object(String member) {
        return new StrictObject(take(member), member);
    }

    public SortedMap<String, String> stringMap(String member) {
        return map(member, CanonicalJson::string);
    }

    public SortedMap<String, SortedSet<String>> setMap(String member) {
        return map(member, (value, key) -> new TreeSet<>(CanonicalJson.strings(value, key)));
    }

    public <T> SortedMap<String, T> map(String member, BiFunction<Object, String, T> convert) {
        SortedMap<String, T> result = new TreeMap<>();
        CanonicalJson.object(take(member), member).forEach((key, value) -> result.put(key, convert.apply(value, key)));
        return result;
    }

    public <T> List<T> list(String member, BiFunction<Object, String, T> convert) {
        List<T> result = new ArrayList<>();
        CanonicalJson.array(take(member), member).forEach(value -> result.add(convert.apply(value, member)));
        return List.copyOf(result);
    }

    /** An array in which nothing may be twice. {@link #set} collapses such an element without a word. */
    public static SortedSet<String> distinct(Object value, String name) {
        SortedSet<String> result = new TreeSet<>();
        for (String element : CanonicalJson.strings(value, name)) {
            if (!result.add(element)) {
                throw new JsonException("'" + name + "' has " + element + " twice");
            }
        }
        return result;
    }

    /** Call last: fails if there is a member that nobody asked for. */
    public void end() {
        if (!remaining.isEmpty()) {
            throw new JsonException("Unknown members in '" + name + "': " + String.join(", ", remaining.keySet()));
        }
    }
}
