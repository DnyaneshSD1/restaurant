package com.platform.analytics;

import com.platform.common.security.Actor;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Which branches a figure covers: one chosen branch, or every branch the caller works at.
 * Row-level security already keeps other restaurants out; this keeps a branch manager to their branches.
 */
public record Scope(boolean all, String[] mine, UUID branch) {

    public static Scope of(Actor actor, UUID branch) {
        if (branch != null) {
            actor.requireBranch(branch);
        }
        return new Scope(actor.allBranches(), actor.branchIds().stream().map(UUID::toString).toArray(String[]::new), branch);
    }

    /** Every branch, for work done by the platform itself. */
    public static Scope everything() {
        return new Scope(true, new String[0], null);
    }

    /** A condition on {@code column}, which holds a branch ID. */
    public String on(String column) {
        return " (:all OR " + column + " = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR " + column + " = :branch::uuid) ";
    }

    public JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec) {
        return spec.param("all", all).param("mine", mine).param("branch", branch);
    }
}
