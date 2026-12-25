package com.example.teashop.club;

import java.util.Locale;
import java.util.Set;

import org.springframework.core.convert.TypeDescriptor;
import org.springframework.core.convert.converter.ConditionalGenericConverter;

/** Reads the code of a printed coupon, which is typed in by hand and may be in any case. */
class PrintedCouponConverter implements ConditionalGenericConverter {

    @Override
    public Set<ConvertiblePair> getConvertibleTypes() {
        return Set.of(new ConvertiblePair(String.class, Coupon.class));
    }

    /** The conversion service asks once for each kind of parameter and remembers the answer. */
    @Override
    public boolean matches(TypeDescriptor source, TypeDescriptor target) {
        return target.hasAnnotation(Printed.class);
    }

    @Override
    public Object convert(Object source, TypeDescriptor sourceType, TypeDescriptor targetType) {
        return new Coupon(source.toString().toUpperCase(Locale.ROOT));
    }
}
