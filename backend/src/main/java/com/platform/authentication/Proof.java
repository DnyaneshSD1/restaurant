package com.platform.authentication;

/** How a person proved who they are. Only PASSWORD, with two-step sign-in, opens the Super Admin portal. */
public enum Proof { CODE, PASSWORD, STAFF_PASSWORD }
