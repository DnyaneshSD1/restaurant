package com.platform.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import org.slf4j.MDC;

/** The one response shape of the API. Success has data; failure has a stable code. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        boolean success, String message, T data, String nextCursor,
        String code, List<FieldError> fields, String requiredPlan,
        Instant timestamp, String correlationId) {

    public record FieldError(String field, String message) {}

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(true, message, data, null, null, null, null, Instant.now(), currentCorrelationId());
    }

    public static <T> ApiResponse<List<T>> page(String message, List<T> data, String nextCursor) {
        return new ApiResponse<>(true, message, data, nextCursor, null, null, null, Instant.now(), currentCorrelationId());
    }

    public static ApiResponse<Void> problem(ErrorCode code, String message, List<FieldError> fields, String requiredPlan) {
        return new ApiResponse<>(false, message, null, null, code.name(), fields, requiredPlan, Instant.now(), currentCorrelationId());
    }

    private static String currentCorrelationId() {
        return MDC.get(CorrelationIdFilter.KEY);
    }
}
