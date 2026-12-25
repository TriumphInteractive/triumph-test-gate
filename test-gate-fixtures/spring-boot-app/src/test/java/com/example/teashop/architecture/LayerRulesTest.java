package com.example.teashop.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** Reads the class files of the shop. It refers to none of its classes. */
class LayerRulesTest {

    private static final JavaClasses SHOP = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.example.teashop");

    @Test
    void pricingKnowsNoOtherPartOfTheShop() {
        noClasses().that().resideInAPackage("com.example.teashop.pricing..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.example.teashop.admin..", "com.example.teashop.catalog..", "com.example.teashop.order..",
                        "com.example.teashop.report..", "com.example.teashop.security..", "com.example.teashop.shell..",
                        "com.example.teashop.shop..", "com.example.teashop.web..")
                .check(SHOP);
    }
}
