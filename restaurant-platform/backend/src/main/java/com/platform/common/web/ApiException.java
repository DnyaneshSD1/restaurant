package com.platform.common.web;

import java.util.List;

/** A failure the caller may see. The message is shown to people, so keep internals out of it. */
public class ApiException extends RuntimeException {
    private final transient List<ApiResponse.FieldError> fields;
    private final ErrorCode code;
    private final String requiredPlan;

    public ApiException(ErrorCode code, String message) {
        this(code, message, null, null);
    }

    private ApiException(ErrorCode code, String message, List<ApiResponse.FieldError> fields, String requiredPlan) {
        super(message);
        this.code = code;
        this.fields = fields;
        this.requiredPlan = requiredPlan;
    }

    public static ApiException field(String field, String message) {
        return new ApiException(ErrorCode.VALIDATION_FAILED, message, List.of(new ApiResponse.FieldError(field, message)), null);
    }

    public static ApiException needsPlan(String message, String plan) {
        return new ApiException(ErrorCode.FEATURE_NOT_IN_PLAN, message, null, plan);
    }

    /** Also used for records of another restaurant, so their existence is never confirmed. */
    public static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "Not found.");
    }

    public ErrorCode code() {
        return code;
    }

    public List<ApiResponse.FieldError> fields() {
        return fields;
    }

    public String requiredPlan() {
        return requiredPlan;
    }
}
