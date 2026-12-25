package com.platform.ai;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What the insights and the assistant send. Money is in paise; ingredient amounts are in their base unit (g, ml or pc). */
public final class AiData {
    private AiData() {}

    /** How sure the platform is, in words a person can act on, with the number behind it. */
    public enum Confidence { HIGH, MEDIUM, LOW }

    public record ForecastLine(UUID branchId, String branch, UUID menuItemId, String name, BigDecimal expected, BigDecimal low, BigDecimal high,
                               BigDecimal modelError, BigDecimal baselineError, Confidence confidence, String explanation, int historyDays, LocalDate madeOn) {}

    /** {@code held} counts dish forecasts not shown because they did no better than "same day last week". */
    public record Forecasts(LocalDate day, List<ForecastLine> items, int held, Run lastRun) {}

    public record Run(Instant startedAt, Instant finishedAt, String outcome) {}

    public record PlanLine(UUID ingredientId, String name, String unit, BigDecimal expectedUse, BigDecimal highUse, BigDecimal onHand, BigDecimal buy) {}

    /** {@code uncovered} lists dishes with sales but no shown forecast, whose ingredients the plan leaves out. */
    public record PurchasePlan(LocalDate day, UUID branchId, String branch, List<PlanLine> ingredients, int dishesCovered, List<String> uncovered, String basis) {}

    /** costPerPlate and margins are null when the dish's stock use is unknown, usually because it has no recipe. */
    public record ProfitLine(UUID menuItemId, String name, long quantity, long revenue, long averagePrice, Long costPerPlate, Long marginPerPlate,
                             BigDecimal marginPercent, Long contribution, BigDecimal costedShare) {}

    public record Profitability(LocalDate from, LocalDate to, List<ProfitLine> items, long revenue, Long cost, BigDecimal marginPercent) {}

    public record Split(String key, long orders, long sales) {}

    public record Customers(LocalDate from, LocalDate to, long customers, long newCustomers, long returning, BigDecimal repeatShare, BigDecimal ordersPerCustomer,
                            BigDecimal daysBetweenOrders, long guestOrders, List<Split> bySource, List<Split> byFulfilment) {}

    public record Recommendation(UUID id, String kind, UUID branchId, String headline, Map<String, Object> evidence, BigDecimal confidence, Confidence level,
                                 Instant createdAt, Instant refreshedAt, Instant dismissedAt, Instant appliedAt) {}

    public record Question(String id, String text, String feature) {}

    /** modelConnected is false until an AI provider is set up; until then only the set questions are answered. */
    public record Catalog(List<Question> questions, boolean modelConnected, Integer questionsLeft) {}

    public record Source(String tool, Map<String, Object> arguments, int rows) {}

    public record Answer(UUID conversationId, String questionId, String text, List<Source> sources, List<Map<String, Object>> rows, Integer questionsLeft, String answeredBy) {}
}
