package com.platform.analytics;

import com.platform.common.web.ApiException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** India days from {@code from} to {@code to}, both included. */
public record Period(LocalDate from, LocalDate to) {
    public static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(INDIA));
    }

    /** Missing dates mean today. A period may not end after today or run longer than {@code maxDays}. */
    public static Period of(LocalDate from, LocalDate to, int maxDays, Clock clock) {
        LocalDate today = today(clock);
        LocalDate end = to == null ? (from == null ? today : from) : to;
        LocalDate start = from == null ? end : from;
        if (start.isAfter(end)) {
            throw ApiException.field("from", "The start date is after the end date.");
        }
        if (end.isAfter(today)) {
            throw ApiException.field("to", "Choose dates up to today.");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > maxDays) {
            throw ApiException.field("from", "Choose at most " + maxDays + " days at a time.");
        }
        return new Period(start, end);
    }

    public static Period lastDays(int days, Clock clock) {
        LocalDate today = today(clock);
        return new Period(today.minusDays(days - 1L), today);
    }

    public long days() {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** The same number of days just before this period, for comparison. */
    public Period previous() {
        return new Period(from.minusDays(days()), from.minusDays(1));
    }

    public Timestamp start() {
        return Timestamp.from(from.atStartOfDay(INDIA).toInstant());
    }

    public Timestamp end() {
        return Timestamp.from(to.plusDays(1).atStartOfDay(INDIA).toInstant());
    }
}
