package com.example.teashop.architecture;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.ClassMetadata;
import org.springframework.stereotype.Component;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Lists the classes of a package with the scanner of Spring, which reads class files and loads no class. */
class FinalClassesTest {

    @Test
    void classesOfPricingThatAreNoBeansAreFinal() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter((reader, factory) -> {
            String name = reader.getClassMetadata().getClassName();
            return !name.endsWith("Test") && !name.endsWith("Spec")
                    && !reader.getAnnotationMetadata().hasAnnotation(Component.class.getName());
        });
        List<String> open = scanner.findCandidateComponents("com.example.teashop.pricing").stream()
                .map(candidate -> (ClassMetadata) ((AnnotatedBeanDefinition) candidate).getMetadata())
                .filter(metadata -> !metadata.isFinal())
                .map(ClassMetadata::getClassName).sorted().toList();
        assertEquals(List.of(), open);
    }
}
