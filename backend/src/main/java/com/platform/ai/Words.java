package com.platform.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Locale;

/** Numbers as an Indian restaurant owner would say them. */
final class Words {
    private Words() {}

    /** ₹1,240 or ₹1,240.50, with Indian digit grouping (₹1,00,000). */
    static String rupees(long paise) {
        long abs = Math.abs(paise);
        String whole = group(abs / 100);
        String text = abs % 100 == 0 ? whole : whole + "." + String.format("%02d", abs % 100);
        return (paise < 0 ? "-₹" : "₹") + text;
    }

    static String count(long n) {
        return (n < 0 ? "-" : "") + group(Math.abs(n));
    }

    /** The last three digits, then pairs: 12,34,567. */
    static String group(long n) {
        String digits = Long.toString(n);
        if (digits.length() <= 3) {
            return digits;
        }
        String out = digits.substring(digits.length() - 3);
        String rest = digits.substring(0, digits.length() - 3);
        while (rest.length() > 2) {
            out = rest.substring(rest.length() - 2) + "," + out;
            rest = rest.substring(0, rest.length() - 2);
        }
        return rest + "," + out;
    }

    static String count(BigDecimal n) {
        return n.stripTrailingZeros().scale() <= 0 ? count(n.longValue()) : n.setScale(1, RoundingMode.HALF_UP).toPlainString();
    }

    static String percent(double value) {
        return BigDecimal.valueOf(value).setScale(0, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    /** 2,400 g becomes 2.4 kg; 750 ml stays 750 ml. */
    static String amount(BigDecimal value, String baseUnit) {
        if (value == null) {
            return "";
        }
        if (("g".equals(baseUnit) || "ml".equals(baseUnit)) && value.abs().compareTo(BigDecimal.valueOf(1000)) >= 0) {
            return value.divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + ("g".equals(baseUnit) ? " kg" : " l");
        }
        BigDecimal shown = "pc".equals(baseUnit) ? value.setScale(0, RoundingMode.CEILING) : value.setScale(0, RoundingMode.HALF_UP);
        return shown.toPlainString() + " " + baseUnit;
    }

    /** 1 (Monday) to 7, plural: "Saturdays". */
    static String weekdays(int isoDay) {
        return DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, Locale.ENGLISH) + "s";
    }

    static String weekday(int isoDay) {
        return DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    /** 19 becomes "7 pm". */
    static String hour(int h) {
        int shown = h % 12 == 0 ? 12 : h % 12;
        return shown + (h < 12 || h == 24 ? " am" : " pm");
    }
}
