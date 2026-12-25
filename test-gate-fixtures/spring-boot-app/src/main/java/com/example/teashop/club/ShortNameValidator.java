package com.example.teashop.club;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Created and initialized once for each place of the constraint, and then kept. It is asked for every value. */
public class ShortNameValidator implements ConstraintValidator<ShortName, String> {

    private int max;

    @Override
    public void initialize(ShortName constraint) {
        max = constraint.max();
    }

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || value.length() <= max;
    }
}
