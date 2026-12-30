package com.agentforge.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Stores the provider enum as its lowercase database value.
 */
@Converter
public class ProviderConverter implements AttributeConverter<Provider, String> {

    @Override
    public String convertToDatabaseColumn(Provider attribute) {
        return attribute == null ? null : attribute.value();
    }

    @Override
    public Provider convertToEntityAttribute(String dbData) {
        return dbData == null ? null : Provider.from(dbData);
    }
}
