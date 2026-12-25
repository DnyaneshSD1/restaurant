package com.platform.analytics;

import com.platform.analytics.AnalyticsData.BranchesReport;
import com.platform.analytics.AnalyticsData.Dashboard;
import com.platform.analytics.AnalyticsData.ItemsReport;
import com.platform.analytics.AnalyticsData.PeaksReport;
import com.platform.analytics.AnalyticsData.SalesReport;
import com.platform.analytics.AnalyticsData.StaffReport;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.subscription.RequiresFeature;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class AnalyticsController {
    private final Dashboards dashboards;
    private final Reports reports;

    AnalyticsController(Dashboards dashboards, Reports reports) {
        this.dashboards = dashboards;
        this.reports = reports;
    }

    @GetMapping("/dashboard")
    @PreAuthorize("hasAuthority('report.basic')")
    @RequiresFeature("dashboard.basic")
    ApiResponse<Dashboard> dashboard(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", dashboards.dashboard(Actor.current(), from, to, branchId));
    }

    @GetMapping("/reports/sales")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ApiResponse<SalesReport> sales(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) UUID branchId, @RequestParam(required = false) String by) {
        return ApiResponse.ok("OK", reports.sales(Actor.current(), from, to, branchId, by));
    }

    @GetMapping("/reports/sales/export")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ResponseEntity<byte[]> salesFile(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) UUID branchId, @RequestParam(required = false) String by) {
        SalesReport r = reports.sales(Actor.current(), from, to, branchId, by);
        return file("sales", r.from(), r.to(), Csv.sales(r.points()));
    }

    @GetMapping("/reports/items")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ApiResponse<ItemsReport> items(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", reports.items(Actor.current(), from, to, branchId));
    }

    @GetMapping("/reports/items/export")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ResponseEntity<byte[]> itemsFile(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) UUID branchId) {
        ItemsReport r = reports.items(Actor.current(), from, to, branchId);
        return file("dishes", r.from(), r.to(), Csv.items(r.items()));
    }

    @GetMapping("/reports/peaks")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ApiResponse<PeaksReport> peaks(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", reports.peaks(Actor.current(), from, to, branchId));
    }

    @GetMapping("/reports/peaks/export")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.sales")
    ResponseEntity<byte[]> peaksFile(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) UUID branchId) {
        PeaksReport r = reports.peaks(Actor.current(), from, to, branchId);
        return file("busy-hours", r.from(), r.to(), Csv.peaks(r.cells()));
    }

    @GetMapping("/reports/branches")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.branch")
    ApiResponse<BranchesReport> branches(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.ok("OK", reports.branches(Actor.current(), from, to));
    }

    @GetMapping("/reports/branches/export")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.branch")
    ResponseEntity<byte[]> branchesFile(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        BranchesReport r = reports.branches(Actor.current(), from, to);
        return file("branches", r.from(), r.to(), Csv.branches(r.branches()));
    }

    @GetMapping("/reports/staff")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.staff")
    ApiResponse<StaffReport> staff(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", reports.staff(Actor.current(), from, to, branchId));
    }

    @GetMapping("/reports/staff/export")
    @PreAuthorize("hasAuthority('report.revenue')")
    @RequiresFeature("analytics.staff")
    ResponseEntity<byte[]> staffFile(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(required = false) UUID branchId) {
        StaffReport r = reports.staff(Actor.current(), from, to, branchId);
        return file("staff", r.from(), r.to(), Csv.staff(r.staff()));
    }

    /** With a byte-order mark, so spreadsheet programs read the rupee sign. */
    private static ResponseEntity<byte[]> file(String name, LocalDate from, LocalDate to, String csv) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=utf-8")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "-" + from + "-to-" + to + ".csv\"")
                .body(("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8));
    }
}
