package com.agentforge.model.dto;

import jakarta.validation.constraints.Size;

/**
 * Partial update. A null field is not changed.
 * apiKey: null keeps the stored credential, a blank value removes it,
 * a non-blank value replaces it.
 */
public record UpdateModelConnectionRequest(
        @Size(max = 120) String name,
        @Size(max = 500) String baseUrl,
        @Size(max = 120) String defaultModel,
        @Size(max = 500) String apiKey) {
}
