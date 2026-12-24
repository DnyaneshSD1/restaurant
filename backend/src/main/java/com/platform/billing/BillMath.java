package com.platform.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The money on a bill, in paise. A discount is shared among the lines by their value, and GST is worked out on
 * what is left, once per rate. Half goes to the centre and half to the state, so the two always match. The total
 * is rounded to the nearest rupee, as Indian bills usually are.
 */
final class BillMath {
    private BillMath() {}

    record Part(long amount, int taxBps, boolean gst) {}

    /** @param charges a delivery fee: added after tax and rounded with the rest */
    record Totals(long subtotal, long discount, long halfTax, long charges, long roundOff) {
        long total() {
            return subtotal - discount + 2 * halfTax + charges + roundOff;
        }
    }

    static Totals totals(List<Part> parts, long discount) {
        return totals(parts, discount, 0);
    }

    static Totals totals(List<Part> parts, long discount, long charges) {
        long subtotal = parts.stream().mapToLong(Part::amount).sum();
        long[] shares = share(discount, parts.stream().mapToLong(Part::amount).toArray());
        Map<Integer, Long> taxable = new TreeMap<>();
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            if (p.gst() && p.taxBps() > 0) {
                taxable.merge(p.taxBps(), p.amount() - shares[i], Long::sum);
            }
        }
        long half = taxable.entrySet().stream().mapToLong(e -> (e.getValue() * e.getKey() + 10_000) / 20_000).sum();
        long before = subtotal - discount + 2 * half + charges;
        long rounded = Math.floorDiv(before + 50, 100) * 100;
        return new Totals(subtotal, discount, half, charges, rounded - before);
    }

    /**
     * Splits an amount in proportion to weights, so the shares always add up to it: each gets its floor, and the
     * paise left over go to the largest remainders, the earlier line first when equal.
     */
    static long[] share(long amount, long[] weights) {
        long[] out = new long[weights.length];
        long total = 0;
        for (long w : weights) {
            total += w;
        }
        if (amount == 0 || total == 0) {
            return out;
        }
        long given = 0;
        List<long[]> remainders = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            BigDecimal exact = BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(weights[i]));
            BigDecimal[] qr = exact.divideAndRemainder(BigDecimal.valueOf(total));
            out[i] = qr[0].longValueExact();
            given += out[i];
            remainders.add(new long[] {qr[1].longValueExact(), i});
        }
        remainders.sort((a, b) -> a[0] != b[0] ? Long.compare(b[0], a[0]) : Long.compare(a[1], b[1]));
        for (int k = 0; given < amount; k++, given++) {
            out[(int) remainders.get(k)[1]]++;
        }
        return out;
    }

    /** A percentage of the subtotal, to the nearest paisa. */
    static long percent(long subtotal, BigDecimal percent) {
        return BigDecimal.valueOf(subtotal).multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact();
    }
}
