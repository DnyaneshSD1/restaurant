package com.platform.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class PricingTest {
    @Test
    void termsFollowIndiasCalendar() {
        Instant jan31 = Instant.parse("2027-01-30T20:00:00Z"); // 31 January, 1:30 am in India
        assertThat(Pricing.termEnd(jan31, "MONTHLY")).isEqualTo(Instant.parse("2027-02-27T20:00:00Z")); // 28 February
        assertThat(Pricing.termEnd(jan31, "ANNUAL")).isEqualTo(Instant.parse("2028-01-30T20:00:00Z"));
    }

    @Test
    void creditIsByWholeDaysRoundedDown() {
        Instant start = Instant.parse("2027-01-01T00:00:00Z");
        Instant end = Instant.parse("2027-01-31T00:00:00Z");
        assertThat(Pricing.termDays(start, end)).isEqualTo(30);
        assertThat(Pricing.wholeDays(Instant.parse("2027-01-11T06:00:00Z"), end)).as("a day begun is not credited").isEqualTo(19);
        assertThat(Pricing.share(39900, 20, 30)).isEqualTo(26600);
        assertThat(Pricing.share(59900, 20, 30)).isEqualTo(39933);
        assertThat(Pricing.share(59900, 40, 30)).as("never more than the term").isEqualTo(59900);
        assertThat(Pricing.share(59900, 0, 30)).isZero();
    }

    @Test
    void taxRoundsToThePaisaAndOffersRoundDown() {
        assertThat(Pricing.tax(13333, 1800)).isEqualTo(2400);
        assertThat(Pricing.tax(39900, 1800)).isEqualTo(7182);
        assertThat(Pricing.tax(-5, 1800)).isZero();
        assertThat(Pricing.discount(39900, 0, 10)).isEqualTo(3990);
        assertThat(Pricing.discount(1999, 0, 15)).isEqualTo(299);
        assertThat(Pricing.discount(1000, 1200, 50)).isZero();
    }

    @Test
    void financialYearsStartInApril() {
        assertThat(Pricing.financialYear(Instant.parse("2027-03-31T19:00:00Z"))).as("half past midnight on 1 April in India").isEqualTo("2728");
        assertThat(Pricing.financialYear(Instant.parse("2027-03-31T17:00:00Z"))).isEqualTo("2627");
    }

    @Test
    void moneyIsWrittenTheIndianWay() {
        assertThat(PlatformBilling.money(12345678)).isEqualTo("₹1,23,456.78");
        assertThat(PlatformBilling.money(5)).isEqualTo("₹0.05");
    }
}
