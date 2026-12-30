package com.agentforge.ai.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Model list result from the internal AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ModelsDto(
        String provider,
        List<ModelInfoDto> models,
        ErrorDto error,
        Boolean cached,
        String fetchedAt,
        String version,
        List<RecommendationDto> recommendations) {

    public ModelsDto(String provider, List<ModelInfoDto> models, ErrorDto error) {
        this(provider, models, error, null, null, null, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModelInfoDto(
            String id,
            String name,
            String model,
            String modifiedAt,
            Long size,
            String digest,
            Object details,
            List<String> capabilities,
            Integer contextLength,
            List<String> recommendedFor,
            String pricingCategory,
            Boolean requiresApiKey,
            Boolean installed,
            Boolean available,
            String source) {

        public ModelInfoDto(
                String id,
                String name,
                String model,
                String modifiedAt,
                Long size,
                String digest,
                Object details) {
            this(id, name, model, modifiedAt, size, digest, details, null, null, null, null, null, null, null, null);
        }

        public ModelInfoDto(
                String id,
                String name,
                String model,
                String modifiedAt,
                Long size,
                String digest,
                Object details,
                List<String> capabilities,
                Integer contextLength,
                List<String> recommendedFor) {
            this(id, name, model, modifiedAt, size, digest, details, capabilities, contextLength, recommendedFor, null, null, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecommendationDto(
            String role,
            String modelId,
            String reason) {
    }
}
