package com.platform.common.web;

/** Rupees the Indian way: ₹1,23,456.78. Amounts are paise. */
public final class Rupees {
    private Rupees() {}

    public static String format(long paise) {
        String sign = paise < 0 ? "-" : "";
        long abs = Math.abs(paise);
        String whole = String.valueOf(abs / 100);
        String last = whole.length() > 3 ? whole.substring(whole.length() - 3) : whole;
        String head = whole.length() > 3 ? whole.substring(0, whole.length() - 3).replaceAll("(\\d)(?=(\\d\\d)+$)", "$1,") + "," : "";
        return sign + "\u20B9" + head + last + "." + String.format("%02d", abs % 100);
    }
}
