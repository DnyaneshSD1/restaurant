package com.platform.common.web;

/** A failure the caller may see. The message is shown to people, so keep internals out of it. */
public class ApiException extends RuntimeException {
    private final ErrorCode code;
    private final String requiredPlan;

    public ApiException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public ApiException(ErrorCode code, String message, String requiredPlan) {
        super(message);
        this.code = code;
        this.requiredPlan = requiredPlan;
    }

    public ErrorCode code() {
        return code;
    }

    public String requiredPlan() {
        return requiredPlan;
    }
}
