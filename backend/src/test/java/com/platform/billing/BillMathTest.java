package com.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BillMathTest {
    @Test
    void sharesAlwaysAddUpAndFollowTheWeights() {
        assertThat(BillMath.share(100, new long[] {1, 1, 1})).containsExactly(34, 33, 33);
        assertThat(BillMath.share(10, new long[] {3, 0, 7})).containsExactly(3, 0, 7);
        assertThat(BillMath.share(0, new long[] {5, 5})).containsExactly(0, 0);
        Random random = new Random(7);
        for (int run = 0; run < 2_000; run++) {
            long[] weights = random.longs(1 + random.nextInt(8), 0, 100_000).toArray();
            long amount = random.nextLong(10_000_000);
            if (Arrays.stream(weights).sum() > 0) {
                assertThat(Arrays.stream(BillMath.share(amount, weights)).sum()).isEqualTo(amount);
            }
        }
    }

    @Test
    void gstIsWorkedOutOncePerRateAndInEqualHalves() {
        BillMath.Totals t = BillMath.totals(List.of(new BillMath.Part(10_001, 500, true), new BillMath.Part(10_001, 500, true), new BillMath.Part(5_000, 1800, true),
                new BillMath.Part(2_000, 500, false)), 0);
        // 5% of 200.02 is 10.001, half is 5.0005, rounded to 5.00; 18% of 50 is 9, half is 4.50
        assertThat(t.halfTax()).isEqualTo(500 + 450);
        assertThat(t.total() % 100).isZero();
        assertThat(Math.abs(t.roundOff())).isLessThanOrEqualTo(50);
    }

    @Test
    void aDeliveryChargeComesAfterTaxAndIsRoundedWithTheRest() {
        // ₹180.50 at 5%: GST 9.025, so 4.51 each; plus ₹25.40 delivery is 214.92, rounded to 215
        BillMath.Totals t = BillMath.totals(List.of(new BillMath.Part(18_050, 500, true)), 0, 2_540);
        assertThat(t.halfTax()).isEqualTo(451);
        assertThat(t.charges()).isEqualTo(2_540);
        assertThat(t.total()).isEqualTo(21_500);
        assertThat(t.roundOff()).isEqualTo(8);
    }

    @Test
    void theFinancialYearStartsInApril() {
        assertThat(Bills.financialYear(LocalDate.of(2027, 3, 31))).isEqualTo("2627");
        assertThat(Bills.financialYear(LocalDate.of(2027, 4, 1))).isEqualTo("2728");
        assertThat(Bills.financialYear(LocalDate.of(2099, 12, 1))).isEqualTo("9900");
        assertThat(Receipts.money(12_500_050)).isEqualTo("₹1,25,000.50");
    }
}
