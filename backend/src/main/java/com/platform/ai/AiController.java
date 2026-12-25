package com.platform.ai;

import com.platform.ai.AiData.Answer;
import com.platform.ai.AiData.Catalog;
import com.platform.ai.AiData.Customers;
import com.platform.ai.AiData.Forecasts;
import com.platform.ai.AiData.Profitability;
import com.platform.ai.AiData.PurchasePlan;
import com.platform.ai.AiData.Recommendation;
import com.platform.analytics.Period;
import com.platform.analytics.Scope;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class AiController {
    record AskInput(UUID conversationId, @Pattern(regexp = "[A-Z_]{1,40}", message = "Choose one of the listed questions") String questionId,
                    @Size(max = 500, message = "Keep the question under 500 characters") String question, UUID branchId) {}

    private final Insights insights;
    private final Recommender recommender;
    private final Assistant assistant;
    private final TenantTransactions transactions;
    private final Clock clock;

    AiController(Insights insights, Recommender recommender, Assistant assistant, TenantTransactions transactions, Clock clock) {
        this.insights = insights;
        this.recommender = recommender;
        this.assistant = assistant;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Forecasts reach a week ahead. */
    private LocalDate forecastDay(LocalDate day) {
        LocalDate today = Period.today(clock);
        LocalDate d = day == null ? today.plusDays(1) : day;
        if (d.isBefore(today) || d.isAfter(today.plusDays(7))) {
            throw ApiException.field("day", "Choose a day from today to a week ahead.");
        }
        return d;
    }

    private Period window(LocalDate from, LocalDate to) {
        return from == null && to == null ? Period.lastDays(Insights.WINDOW_DAYS, clock) : Period.of(from, to, 366, clock);
    }

    @GetMapping("/insights/forecasts")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.forecast")
    ApiResponse<Forecasts> forecasts(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day, @RequestParam(required = false) UUID branchId) {
        Actor actor = Actor.current();
        LocalDate d = forecastDay(day);
        Scope scope = Scope.of(actor, branchId);
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> insights.forecasts(d, scope)));
    }

    @GetMapping("/insights/purchase-plan")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.forecast")
    ApiResponse<PurchasePlan> purchasePlan(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day, @RequestParam UUID branchId) {
        Actor actor = Actor.current();
        actor.requireBranch(branchId);
        LocalDate d = forecastDay(day);
        LocalDate today = Period.today(clock);
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> insights.purchasePlan(d, branchId, today)));
    }

    @GetMapping("/insights/profitability")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.profitability")
    ApiResponse<Profitability> profitability(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID branchId) {
        Actor actor = Actor.current();
        Period p = window(from, to);
        Scope scope = Scope.of(actor, branchId);
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> insights.profitability(p, scope)));
    }

    @GetMapping("/insights/customers")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.customers")
    ApiResponse<Customers> customers(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID branchId) {
        Actor actor = Actor.current();
        Period p = window(from, to);
        Scope scope = Scope.of(actor, branchId);
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> insights.customers(p, scope)));
    }

    @GetMapping("/insights/recommendations")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.recommendations")
    ApiResponse<List<Recommendation>> recommendations(@RequestParam(required = false) String status) {
        return ApiResponse.ok("OK", recommender.list(Actor.current(), status));
    }

    @PostMapping("/insights/recommendations/refresh")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.recommendations")
    ApiResponse<List<Recommendation>> refresh() {
        return ApiResponse.ok("Suggestions are up to date", recommender.refreshNow(Actor.current()));
    }

    @PostMapping("/insights/recommendations/{id}/dismiss")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.recommendations")
    ApiResponse<Recommendation> dismiss(@PathVariable UUID id) {
        return ApiResponse.ok("Dismissed. It won't come back for 30 days.", recommender.act(Actor.current(), id, false));
    }

    @PostMapping("/insights/recommendations/{id}/apply")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("ai.recommendations")
    ApiResponse<Recommendation> apply(@PathVariable UUID id) {
        return ApiResponse.ok("Marked as done", recommender.act(Actor.current(), id, true));
    }

    @GetMapping("/assistant/questions")
    @PreAuthorize("hasAuthority('ai.ask')")
    @RequiresFeature("ai.assistant")
    ApiResponse<Catalog> questions() {
        return ApiResponse.ok("OK", assistant.catalog(Actor.current()));
    }

    @PostMapping("/assistant/questions")
    @PreAuthorize("hasAuthority('ai.ask')")
    @RequiresFeature("ai.assistant")
    ApiResponse<Answer> ask(@Valid @RequestBody AskInput input) {
        return ApiResponse.ok("OK", assistant.ask(Actor.current(), input.conversationId(), input.questionId(), input.question(), input.branchId()));
    }
}
