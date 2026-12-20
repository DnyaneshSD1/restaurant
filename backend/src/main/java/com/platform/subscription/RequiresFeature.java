package com.platform.subscription;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The endpoint needs a feature of the restaurant's plan. Name the feature, never the plan. */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresFeature {
    String value();

    /** Allowed after expiry, so staff can finish what is open: closing a bill, completing an order. */
    boolean finishesOpenWork() default false;
}
