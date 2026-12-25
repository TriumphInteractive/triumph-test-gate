package com.example.teashop.club;

import org.springframework.core.convert.converter.Converter;

/** An ordinary converter: it runs for every request. */
class TeaCodeConverter implements Converter<String, TeaCode> {

    @Override
    public TeaCode convert(String source) {
        return new TeaCode("T" + source.strip());
    }
}
