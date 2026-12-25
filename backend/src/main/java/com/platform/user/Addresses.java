package com.platform.user;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A person's saved addresses, for delivery orders. Belong to the person, not to any restaurant; erased with the account. */
@RestController
@RequestMapping("/api/v1/me/addresses")
class Addresses {
    static final int MOST = 10;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Address(@NotBlank(message = "Enter the house and street") @Size(max = 200) String line1, @Size(max = 200) String line2,
                   @NotBlank(message = "Enter the city") @Size(max = 80) String city,
                   @NotNull @Pattern(regexp = "[0-9]{2}", message = "Choose the state") String stateCode,
                   @NotNull @Pattern(regexp = "[1-9][0-9]{5}", message = "Enter a 6-digit PIN code") String pinCode,
                   @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude, @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Saved(UUID id, @Size(max = 40) String label, @NotNull @Valid Address address) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;

    Addresses(JdbcClient jdbc, TenantTransactions transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @GetMapping
    ApiResponse<List<Saved>> list() {
        Actor a = Actor.current();
        return ApiResponse.ok("OK", transactions.in(a.self(), () -> jdbc.sql(SELECT + " WHERE user_id = ? ORDER BY created_at").param(a.userId()).query((r, n) -> saved(r)).list()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<Saved> save(@Valid @RequestBody Saved body) {
        Actor a = Actor.current();
        Address x = body.address();
        return ApiResponse.ok("Address saved", transactions.in(a.self(), () -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))").param(a.userId().toString()).query(r -> {});
            if (jdbc.sql("SELECT count(*) FROM user_address WHERE user_id = ?").param(a.userId()).query(Long.class).single() >= MOST) {
                throw new ApiException(ErrorCode.CONFLICT, "You can keep up to " + MOST + " addresses. Delete one first.");
            }
            UUID id = jdbc.sql("""
                    INSERT INTO user_address (user_id, label, line1, line2, city, state_code, pin_code, latitude, longitude) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                    .param(a.userId()).param(blank(body.label())).param(x.line1().strip()).param(blank(x.line2())).param(x.city().strip()).param(x.stateCode()).param(x.pinCode())
                    .param(x.latitude()).param(x.longitude()).query(UUID.class).single();
            return jdbc.sql(SELECT + " WHERE id = ?").param(id).query((r, n) -> saved(r)).single();
        }));
    }

    @DeleteMapping("/{id}")
    ApiResponse<Void> delete(@PathVariable UUID id) {
        Actor a = Actor.current();
        int gone = transactions.in(a.self(), () -> jdbc.sql("DELETE FROM user_address WHERE id = ? AND user_id = ?").param(id).param(a.userId()).update());
        if (gone == 0) {
            throw ApiException.notFound();
        }
        return ApiResponse.ok("Address deleted", null);
    }

    private static final String SELECT = "SELECT id, label, line1, line2, city, state_code, pin_code, latitude, longitude FROM user_address";

    private static Saved saved(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Saved(r.getObject(1, UUID.class), r.getString(2),
                new Address(r.getString(3), r.getString(4), r.getString(5), r.getString(6).strip(), r.getString(7), r.getBigDecimal(8), r.getBigDecimal(9)));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
