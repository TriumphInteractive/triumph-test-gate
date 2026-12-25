package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.MergedBeanDefinitionPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.format.AnnotationFormatterFactory;
import org.springframework.format.Parser;
import org.springframework.format.Printer;
import org.springframework.format.support.FormattingConversionService;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/** Stands for the code that a framework asks once, outside of the creation of anything, and whose answer it keeps. */
final class Once {

    private Once() {
    }

    static String merged() {
        return "merged";
    }

    static String printer() {
        return "*";
    }
}

/** No context: what this service keeps, it keeps for every test class of the JVM. */
final class Formats {

    private static final FormattingConversionService SERVICE = new FormattingConversionService();

    static {
        SERVICE.addFormatterForFieldAnnotation(new MaskedFactory());
    }

    private Formats() {
    }

    static String print(Card card) throws NoSuchFieldException {
        return (String) SERVICE.convert(card.number, new TypeDescriptor(Card.class.getDeclaredField("number")),
                TypeDescriptor.valueOf(String.class));
    }
}

/** Spring asks this for the definition of a bean when it first creates the bean, and never again. */
class OwnMerging implements MergedBeanDefinitionPostProcessor {

    @Override
    public void postProcessMergedBeanDefinition(RootBeanDefinition definition, Class<?> type, String name) {
        if (name.equals("sample")) {
            definition.setAttribute("merged", Once.merged());
        }
    }
}

@Configuration(proxyBeanMethods = false)
class MergingConfiguration {

    @Bean
    static OwnMerging merging() {
        return new OwnMerging();
    }

    @Bean
    @Scope("prototype")
    StringBuilder sample() {
        return new StringBuilder("sample");
    }
}

@SpringJUnitConfig(MergingConfiguration.class)
class MergedFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("sample", context.getBean("sample").toString());
    }
}

@SpringJUnitConfig(MergingConfiguration.class)
class MergedSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("sample", context.getBean("sample").toString());
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface Masked {
}

class Card {

    @Masked
    String number;

    Card(String number) {
        this.number = number;
    }
}

/** A conversion service asks the factory once for each annotation and type, and keeps the printer. */
class MaskedFactory implements AnnotationFormatterFactory<Masked> {

    @Override
    public Set<Class<?>> getFieldTypes() {
        return Set.of(String.class);
    }

    @Override
    public Printer<?> getPrinter(Masked annotation, Class<?> fieldType) {
        String mask = Once.printer();
        return (Printer<String>) (text, locale) -> mask.repeat(text.length());
    }

    @Override
    public Parser<?> getParser(Masked annotation, Class<?> fieldType) {
        return (text, locale) -> text;
    }
}

class FormatFirstRecorded {

    @Test
    void test() throws Exception {
        assertEquals("****", Formats.print(new Card("1234")));
    }
}

class FormatSecondRecorded {

    @Test
    void test() throws Exception {
        assertEquals("**", Formats.print(new Card("12")));
    }
}
