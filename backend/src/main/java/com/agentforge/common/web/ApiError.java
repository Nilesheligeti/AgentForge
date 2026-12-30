package com.agentforge.common.web;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Standard error body for all API errors.
 * error: stable machine-readable code. message: safe text for humans.
 * details: optional field-level messages for validation errors.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String error, String message, Map<String, String> details) {

    public static ApiError of(String error, String message) {
        return new ApiError(error, message, null);
    }
}
