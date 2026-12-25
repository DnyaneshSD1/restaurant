package com.platform.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What the dashboard and reports send. Money is in paise. */
public final class AnalyticsData {
    private AnalyticsData() {}

    /** A widget the plan leaves out is null and named in {@code locked}, so the screen can say why instead of showing zeros. */
    public record Dashboard(LocalDate from, LocalDate to, UUID branchId, long sales, long netSales, long paid, long bills, long orders, long pending, long completed, long cancelled,
                            long averageOrder, Compare previous, String trendBy, List<Point> trend, List<ItemSales> bestSellers, List<PaymentLine> payments,
                            List<LowStock> lowStock, List<BranchLine> branches, List<StaffLine> staff, List<String> locked, Instant generatedAt) {}

    /** The same number of days just before. */
    public record Compare(LocalDate from, LocalDate to, long sales, long orders, long averageOrder) {}

    public record Point(Instant at, long orders, long sales) {}

    public record ItemSales(UUID menuItemId, String name, long quantity, long revenue) {}

    public record PaymentLine(String method, long payments, long amount, long refunded) {}

    public record LowStock(UUID ingredientId, String name, String unit, BigDecimal quantity, BigDecimal reorderLevel, UUID branchId, String branch) {}

    public record BranchLine(UUID branchId, String name, long orders, long cancelled, long sales, long averageOrder, long previousSales) {}

    public record StaffLine(UUID membershipId, String name, long ordersTaken, long paymentsTaken, long amountTaken, long minutesWorked) {}

    // ---- Reports, from the summary tables ----

    public record SalesPoint(Instant at, long orders, long cancelled, long appOrders, long gross, long discount, long tax, long delivery, long net, long sales) {}

    public record SalesReport(LocalDate from, LocalDate to, String by, List<SalesPoint> points, SalesPoint total, SalesPoint previousTotal, Instant asOf) {}

    public record ItemLine(UUID menuItemId, String name, String category, long quantity, long orders, long revenue, BigDecimal share, long previousQuantity,
                           BigDecimal change) {}

    public record ItemsReport(LocalDate from, LocalDate to, List<ItemLine> items, long revenue, Instant asOf) {}

    public record BranchesReport(LocalDate from, LocalDate to, List<BranchLine> branches, Instant asOf) {}

    public record StaffReport(LocalDate from, LocalDate to, List<StaffLine> staff) {}

    /** weekday is 1 (Monday) to 7 (Sunday), as ISO counts. Averages are per day the restaurant was open. */
    public record PeakCell(int weekday, int hour, BigDecimal orders, long sales) {}

    public record PeakDay(int weekday, int days, BigDecimal orders, long sales) {}

    public record PeaksReport(LocalDate from, LocalDate to, List<PeakCell> cells, List<PeakDay> weekdays, Instant asOf) {}
}
