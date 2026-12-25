package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DatabindContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.annotation.JsonTypeIdResolver;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.impl.TypeIdResolverBase;

/** Stands for the code that Jackson asks once, after it has made a serializer or a deserializer, and whose answer it keeps. */
final class Json {

    /** No context: what this mapper keeps, it keeps for every test class of the JVM. */
    static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {
    }

    static String writtenIds() {
        return "sent";
    }

    static String readIds() {
        return "received";
    }

    static int forProperty() {
        return 2;
    }
}

/** Jackson makes the resolver of the type ids of a base type, and initializes it, when it first writes such a value. */
@JsonTypeInfo(use = JsonTypeInfo.Id.CUSTOM, property = "kind")
@JsonTypeIdResolver(SentIds.class)
interface Sent {
}

record Parcel(int weight) implements Sent {
}

class SentIds extends TypeIdResolverBase {

    private static final long serialVersionUID = 1;

    private String id;

    @Override
    public void init(JavaType baseType) {
        id = Json.writtenIds();
    }

    @Override
    public String idFromValue(DatabindContext context, Object value) {
        return id;
    }

    @Override
    public String idFromValueAndType(DatabindContext context, Object value, Class<?> suggestedType) {
        return id;
    }

    @Override
    public JsonTypeInfo.Id getMechanism() {
        return JsonTypeInfo.Id.CUSTOM;
    }
}

/** The same when it first reads a value of a base type. */
@JsonTypeInfo(use = JsonTypeInfo.Id.CUSTOM, property = "kind")
@JsonTypeIdResolver(ReceivedIds.class)
interface Received {
}

record Letter(int pages) implements Received {
}

class ReceivedIds extends TypeIdResolverBase {

    private static final long serialVersionUID = 1;

    private String id;

    @Override
    public void init(JavaType baseType) {
        id = Json.readIds();
    }

    @Override
    public String idFromValue(DatabindContext context, Object value) {
        return id;
    }

    @Override
    public String idFromValueAndType(DatabindContext context, Object value, Class<?> suggestedType) {
        return id;
    }

    @Override
    public JavaType typeFromId(DatabindContext context, String typeId) {
        return context.constructType(Letter.class);
    }

    @Override
    public JsonTypeInfo.Id getMechanism() {
        return JsonTypeInfo.Id.CUSTOM;
    }
}

@JsonSerialize(using = ScaledSerializer.class)
record Scaled(int value) {
}

/** Jackson asks a serializer that it has already which serializer to use for a property, and keeps the answer there. */
class ScaledSerializer extends ValueSerializer<Scaled> {

    private final int factor;

    ScaledSerializer() {
        this(1);
    }

    private ScaledSerializer(int factor) {
        this.factor = factor;
    }

    @Override
    public ValueSerializer<?> createContextual(SerializationContext context, BeanProperty property) {
        return property == null ? this : new ScaledSerializer(Json.forProperty());
    }

    @Override
    public void serialize(Scaled value, JsonGenerator generator, SerializationContext context) {
        generator.writeNumber(value.value() * factor);
    }
}

/** The type of the property says nothing, so Jackson looks for the serializer when it writes the first value. */
record Wrapping(Object held) {
}

class ContextualFirstRecorded {

    @Test
    void test() {
        assertEquals("{\"kind\":\"sent\",\"weight\":3}", Json.MAPPER.writeValueAsString(new Parcel(3)));
        assertEquals(new Letter(2), Json.MAPPER.readValue("{\"kind\":\"received\",\"pages\":2}", Received.class));
        assertEquals("5", Json.MAPPER.writeValueAsString(new Scaled(5)));
    }
}

/** Jackson has the serializer of the value already. Only the question for the property is new. */
class ContextualSecondRecorded {

    @Test
    void test() {
        assertEquals("{\"held\":10}", Json.MAPPER.writeValueAsString(new Wrapping(new Scaled(5))));
    }
}

class ContextualThirdRecorded {

    @Test
    void test() {
        assertEquals("{\"kind\":\"sent\",\"weight\":4}", Json.MAPPER.writeValueAsString(new Parcel(4)));
        assertEquals(new Letter(1), Json.MAPPER.readValue("{\"kind\":\"received\",\"pages\":1}", Received.class));
        assertEquals("{\"held\":14}", Json.MAPPER.writeValueAsString(new Wrapping(new Scaled(7))));
    }
}
