package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.util.Arrays;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

public class UnchangedTest {

    @Test
    void test() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new ObjectOutputStream(out).writeObject(new Plain());
        Plain copy = (Plain) new ObjectInputStream(new ByteArrayInputStream(out.toByteArray())).readObject();
        assertEquals(5, copy.loop());
        System.out.println("PLAIN " + describe(Plain.class));
    }

    /** Everything that reflection and serialization see. */
    public static String describe(Class<?> type) {
        TreeSet<String> members = new TreeSet<>();
        Arrays.stream(type.getDeclaredMethods()).forEach(member -> members.add(member.toString()));
        Arrays.stream(type.getDeclaredFields()).forEach(member -> members.add(member.toString()));
        Arrays.stream(type.getDeclaredConstructors()).forEach(member -> members.add(member.toString()));
        return ObjectStreamClass.lookup(type).getSerialVersionUID() + " " + members;
    }
}
