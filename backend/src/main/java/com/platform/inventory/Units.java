package com.platform.inventory;

import com.platform.common.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/** Kilograms to grams, litres to millilitres, dozens to pieces. The unit table in the database says the same. */
public final class Units {
    private record Unit(String base, int factor) {}

    private static final Map<String, Unit> UNITS = Map.of("g", new Unit("g", 1), "kg", new Unit("g", 1000), "ml", new Unit("ml", 1), "l", new Unit("ml", 1000),
            "pc", new Unit("pc", 1), "dozen", new Unit("pc", 12));
    private static final Map<String, String> KIND = Map.of("g", "weight", "ml", "volume", "pc", "pieces");

    private Units() {}

    /** The amount in the base unit, refusing a unit of the wrong kind, such as litres of paneer counted in grams. */
    public static BigDecimal toBase(BigDecimal quantity, String unit, String base, String field, String name) {
        Unit u = UNITS.get(unit);
        if (u == null || !u.base().equals(base)) {
            throw ApiException.field(field, name + " is measured by " + KIND.get(base) + ". Use " + choices(base) + ".");
        }
        return quantity.multiply(BigDecimal.valueOf(u.factor())).setScale(3, RoundingMode.HALF_UP);
    }

    public static int factor(String unit) {
        return UNITS.get(unit).factor();
    }

    /** How much there is, the way a cook would say it: 1.25 kg rather than 1250 g. */
    public static String words(BigDecimal quantity, String base) {
        BigDecimal q = quantity.stripTrailingZeros();
        if (!"pc".equals(base) && q.abs().compareTo(BigDecimal.valueOf(1000)) >= 0) {
            return q.divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + ("g".equals(base) ? " kg" : " l");
        }
        return q.setScale(Math.max(0, Math.min(3, q.scale())), RoundingMode.HALF_UP).toPlainString() + ("pc".equals(base) ? " pieces" : " " + base);
    }

    private static String choices(String base) {
        return switch (base) {
            case "g" -> "g or kg";
            case "ml" -> "ml or l";
            default -> "pieces or dozens";
        };
    }
}
