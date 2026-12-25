package com.platform.subscription;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/** Money and time for subscriptions. All amounts are paise; terms follow India's calendar. */
final class Pricing {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private Pricing() {}

    /** The end of a term that starts at {@code from}: the same time a month or a year later. */
    static Instant termEnd(Instant from, String cycle) {
        var start = from.atZone(INDIA);
        return ("ANNUAL".equals(cycle) ? start.plusYears(1) : start.plusMonths(1)).toInstant();
    }

    /** Whole days, rounded down: a day already begun is not credited. */
    static long wholeDays(Instant from, Instant to) {
        return to.isAfter(from) ? Duration.between(from, to).toDays() : 0;
    }

    /** Days in a term, rounded to the nearest day so a month of 30 days and 23 hours counts 31. */
    static long termDays(Instant from, Instant to) {
        return Math.max(1, Math.round(Duration.between(from, to).toMinutes() / 1440.0));
    }

    /** The part of {@code full} for {@code days} of a {@code term}-day term, rounded down to the paisa. */
    static long share(long full, long days, long term) {
        return days <= 0 ? 0 : BigDecimal.valueOf(full).multiply(BigDecimal.valueOf(Math.min(days, term))).divide(BigDecimal.valueOf(term), 0, RoundingMode.DOWN).longValueExact();
    }

    /** GST on an amount, to the nearest paisa. */
    static long tax(long taxable, int bps) {
        return BigDecimal.valueOf(Math.max(taxable, 0)).multiply(BigDecimal.valueOf(bps)).divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** An offer's share, rounded down, never more than what is left after the credit. */
    static long discount(long subtotal, long credit, int percentOff) {
        long base = Math.max(subtotal - credit, 0);
        return BigDecimal.valueOf(base).multiply(BigDecimal.valueOf(percentOff)).divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).longValueExact();
    }

    /** India's financial year from April: 2026-27 is written 2627. */
    static String financialYear(Instant at) {
        var day = at.atZone(INDIA).toLocalDate();
        int start = day.getMonthValue() >= 4 ? day.getYear() : day.getYear() - 1;
        return String.format("%02d%02d", start % 100, (start + 1) % 100);
    }
}
