package com.platform.logistics;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class LogisticsData {
    private LogisticsData() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Zone(UUID id, @NotNull UUID branchId, @NotBlank(message = "Enter a name") @Size(max = 60) String name,
                @Size(max = 100, message = "Use at most 100 PIN codes") List<@Pattern(regexp = "^[1-9][0-9]{5}$", message = "Enter 6-digit PIN codes") String> pinCodes,
                Integer radiusMetres, @NotNull(message = "Enter the delivery fee") @PositiveOrZero @Max(100_000) Long fee,
                @PositiveOrZero @Max(10_000_000) Long minimumOrder, @NotNull(message = "Enter how long delivery takes") @Min(value = 5, message = "Enter 5 to 240 minutes") @Max(value = 240, message = "Enter 5 to 240 minutes") Integer etaMinutes,
                Boolean active) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Partner(UUID id, @NotBlank(message = "Enter a name") @Size(max = 80) String name,
                   @Pattern(regexp = "^\\+91[6-9]\\d{9}$", message = "Enter a 10-digit Indian mobile number") String phone,
                   UUID membershipId, @Size(max = 60) String provider, @NotNull Boolean active, String memberName) {}

    record Assign(@NotNull(message = "Choose who delivers it") UUID partnerId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Delivery(UUID id, UUID orderId, String number, UUID branchId, String branchName, String status, String zone, String customerName, String phone,
                    Map<String, Object> address, String landmark, String notes, List<Item> items, long total, long cashToCollect, UUID partnerId, String partnerName,
                    Instant assignedAt, Instant promisedAt, Instant pickedUpAt, Instant deliveredAt, int version, List<String> allowedNext,
                    String provider, String providerStatus, Long providerFee, String trackingUrl, String courierName, String courierPhone, boolean canBookRider) {}

    record Item(String name, int quantity) {}
}
