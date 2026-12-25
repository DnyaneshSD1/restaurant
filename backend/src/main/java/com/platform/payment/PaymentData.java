package com.platform.payment;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class PaymentData {
    private PaymentData() {}

    static final List<String> COUNTER = List.of("CASH", "UPI", "CREDIT_CARD", "DEBIT_CARD", "NET_BANKING", "WALLET");

    record Input(@NotNull @Pattern(regexp = "CASH|UPI|CREDIT_CARD|DEBIT_CARD|NET_BANKING|WALLET|PAYMENT_LINK", message = "Choose how it is paid") String method,
                 @NotNull @Positive(message = "Enter an amount") Long amount,
                 @Pattern(regexp = "\\+91[6-9][0-9]{9}", message = "Enter a 10-digit Indian mobile number") String guestPhone) {}

    record RefundInput(@NotNull @Positive(message = "Enter an amount") Long amount, @NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason") String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Refund(UUID id, UUID paymentId, long amount, String status, String reason, Instant createdAt, Instant settledAt, String creditNoteNumber, String failureReason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Payment(UUID id, UUID billId, UUID branchId, String billLabel, String method, long amount, long refunded, String status, boolean online, String linkUrl,
                   String failureReason, String takenBy, Instant createdAt, Instant capturedAt, List<Refund> refunds) {}

    record Connect(@NotBlank String authorizationCode, @NotBlank String state) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Gateway(String provider, String status, boolean available, String accountRef, String mode, String webhookUrl, String connectUrl, Instant connectedAt, String problem) {}

    record ShiftOpen(@NotNull UUID branchId, @NotNull @PositiveOrZero(message = "Enter the cash in the drawer") Long openingCash) {}

    record ShiftClose(@NotNull @PositiveOrZero(message = "Enter the cash you counted") Long countedCash, @Size(max = 300) String note) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Shift(UUID id, UUID branchId, String branchName, long openingCash, long cashTaken, long cashRefunded, long expectedCash, Long countedCash, Long difference,
                 String note, String openedBy, String closedBy, Instant openedAt, Instant closedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(String entityId, String kind, long amount, long fee, long tax, UUID paymentId, String billLabel, String problem) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Settlement(UUID id, String reference, String utr, LocalDate settledOn, long gross, long fee, long net, String match, int items, int problems, List<Line> lines) {}

    record Check(int settlements, int problems) {}
}
