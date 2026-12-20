package com.platform.common.web;

/** Codes clients may depend on. Add new ones; never rename an old one. */
public enum ErrorCode {
    BAD_REQUEST(400), UNAUTHENTICATED(401), FEATURE_NOT_IN_PLAN(402), SUBSCRIPTION_EXPIRED(402), USAGE_LIMIT_REACHED(402),
    FORBIDDEN(403), TENANT_SUSPENDED(403), NOT_FOUND(404), METHOD_NOT_ALLOWED(405), CONFLICT(409), DUPLICATE_REQUEST(409),
    VALIDATION_FAILED(422), ILLEGAL_TRANSITION(422), TOO_MANY_ATTEMPTS(429), INTERNAL_ERROR(500), UNAVAILABLE(503);

    private final int status;

    ErrorCode(int status) {
        this.status = status;
    }

    public int status() {
        return status;
    }
}
