package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ErrorCodeTableTest {

    private static final String ROW = "<bean id=\"Own\" class=\"org.springframework.jdbc.support.SQLErrorCodes\">%s</bean>";

    @Test
    void codesAndTranslatorsAreRows() {
        assertTrue(ErrorCodeTable.hasOnlyRows("""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE beans PUBLIC "-//SPRING//DTD BEAN//EN" "https://www.springframework.org/dtd/spring-beans.dtd">
                <!-- <import resource="no"/> -->
                <beans>
                    <bean id='Own' class='org.springframework.jdbc.support.SQLErrorCodes'>
                        <property name="databaseProductNames"><list><value>Own</value></list></property>
                        <property name="customSqlExceptionTranslatorClass"
                                  value="p.Translator"/>
                    </bean>
                </beans>"""));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<bean id=\"Own\" class=\"p.Table\" factory-method=\"create\"/>",
            "<bean id=\"Own\" class=\"p.OwnCodes\"/>",
            "<bean id=\"Own\" parent=\"other\"/>",
            "<import resource=\"other.xml\"/>",
            "<util:list id=\"a\"/>",
            "<bean id=\"Own\" class=\"org.springframework.jdbc.support.SQLErrorCodes\" factory-method=\"create\"/>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\"><property name=\"a\" ref=\"b\"/></bean>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\"><property name=\"a\" value=\"#{p.A.b()}\"/></bean>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\"><property name=\"a\"><bean class=\"p.A\"/></property></bean>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\" lazy-init=true/>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\"><property name=\"customSqlExceptionTranslator.rule\" value=\"a\"/></bean>",
            "<bean class=\"org.springframework.jdbc.support.SQLErrorCodes\"><property name=\"customTranslations\" value=\"a\"/></bean>",
            "<bean xmlns=\"http://example.com/own\" class=\"org.springframework.jdbc.support.SQLErrorCodes\"/>",
            ""})
    void everythingElseCanComputeCodes(String definition) {
        assertFalse(ErrorCodeTable.hasOnlyRows("<beans>" + definition + "</beans>"));
        assertFalse(ErrorCodeTable.hasOnlyRows("<beans>" + definition + (definition.isEmpty() ? "" : ROW.formatted(""))
                + "</beans>"));
    }

    @Test
    void anotherNamespaceCanHaveAHandlerOfItsOwn() {
        String xml = "<beans xmlns=\"%s\">" + ROW.formatted("") + "</beans>";
        assertTrue(ErrorCodeTable.hasOnlyRows(xml.replace("%s", "http://www.springframework.org/schema/beans")));
        assertFalse(ErrorCodeTable.hasOnlyRows(xml.replace("%s", "http://example.com/own")));
    }

    @Test
    void aDocumentTypeWithEntitiesCanBeAnything() {
        assertFalse(ErrorCodeTable.hasOnlyRows("<!DOCTYPE beans [<!ENTITY a SYSTEM \"b.xml\">]><beans>&a;"
                + ROW.formatted("") + "</beans>"));
    }
}
