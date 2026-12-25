package com.platform.subscription;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What the subscription API reads and writes. Public so the Super Admin module can use the same shapes. */
public final class SubscriptionData {
    private SubscriptionData() {}

    private static final String PLAN = "BASIC|PRO|ELITE|ELITE_PLUS";
    private static final String CYCLE = "MONTHLY|ANNUAL";

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Feature(String feature, boolean included, String lowestPlan) {}

    public record Price(String cycle, long perBranch, LocalDate validFrom) {}

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Plan(String code, String name, long monthlyPerBranch, long annualPerBranch, List<Feature> features, List<Price> nextPrices) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Invoice(UUID id, String number, String kind, String description, String plan, String cycle, int branchCount, long subtotal, long credit, long discount,
                          long tax, long total, String status, Instant issuedAt, Instant dueAt, Instant paidAt, Instant coversFrom, Instant coversTo, String pdfUrl,
                          UUID restaurantId, String restaurantName, String paidNote, String voidReason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record View(UUID id, String plan, String planName, String nextPlan, String cycle, String nextCycle, String status, int branchCount, long renewalTotal,
                       Instant periodStart, Instant periodEnd, Instant graceUntil, boolean autoRenew, boolean canPayOnline, List<Invoice> openInvoices) {}

    public record Change(@Pattern(regexp = PLAN, message = "Choose a plan") String plan, @Pattern(regexp = CYCLE, message = "Choose monthly or annual") String cycle,
                         Boolean autoRenew, @Pattern(regexp = "[A-Za-z0-9]{3,20}", message = "Offer codes are 3 to 20 letters and digits") String promotionCode) {}

    public record Quote(String when, String plan, String cycle, long subtotal, long credit, long discount, long tax, long chargeNow, long nextRenewal, Instant effectiveAt,
                        String explanation) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Checkout(String providerOrderId, String publicKey, long amount, UUID invoiceId, String description, String name, Prefill prefill) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Prefill(String email, String contact) {}

    public record CheckoutStart(@NotNull UUID invoiceId) {}

    public record CheckoutResult(@NotBlank String providerOrderId, @NotBlank String providerPaymentId, @NotBlank String signature) {}

    public record PlanUpdate(@NotNull @Size(max = 100) List<@NotBlank String> features, @PositiveOrZero Long monthlyPerBranch, @PositiveOrZero Long annualPerBranch,
                             LocalDate validFrom, @Size(max = 300) String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Promotion(UUID id, @NotBlank @Pattern(regexp = "[A-Z0-9]{3,20}", message = "Use 3 to 20 capital letters and digits") String code,
                            @Pattern(regexp = PLAN) String plan, @NotNull @Min(1) @Max(100) Integer percentOff, @NotNull Instant startsAt, @NotNull Instant endsAt, Integer redeemed) {}

    public record Override(@Pattern(regexp = PLAN) String plan, @Pattern(regexp = CYCLE) String cycle, Instant periodEnd,
                           @Pattern(regexp = "ACTIVE|EXPIRED", message = "Choose ACTIVE or EXPIRED") String status,
                           @NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason") String reason) {}

    public record Paid(@NotBlank(message = "Say how it was paid") @Size(min = 3, max = 200, message = "Say how it was paid") String note) {}

    public record VoidInput(@NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason") String reason) {}
}
