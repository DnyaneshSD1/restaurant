package com.platform.analytics;

import com.platform.analytics.AnalyticsData.BranchLine;
import com.platform.analytics.AnalyticsData.ItemLine;
import com.platform.analytics.AnalyticsData.PeakCell;
import com.platform.analytics.AnalyticsData.SalesPoint;
import com.platform.analytics.AnalyticsData.StaffLine;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** Reports as spreadsheet files. Money is in rupees; times are India time. */
final class Csv {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(Period.INDIA);

    private Csv() {}

    static String sales(List<SalesPoint> points) {
        return table("Starting,Orders,Cancelled,From delivery apps,Gross (₹),Discount (₹),Net sales (₹),GST (₹),Delivery (₹),Sales (₹)", points,
                p -> row(when(p.at()), p.orders(), p.cancelled(), p.appOrders(), rupees(p.gross()), rupees(p.discount()), rupees(p.net()), rupees(p.tax()), rupees(p.delivery()), rupees(p.sales())));
    }

    static String items(List<ItemLine> items) {
        return table("Dish,Category,Quantity,Orders,Revenue before discounts (₹),Share of revenue (%),Quantity in the previous period,Change (%)", items,
                i -> row(i.name(), i.category(), i.quantity(), i.orders(), rupees(i.revenue()), i.share(), i.previousQuantity(), i.change()));
    }

    static String branches(List<BranchLine> branches) {
        return table("Branch,Orders,Cancelled,Sales (₹),Average order (₹),Sales in the previous period (₹)", branches,
                b -> row(b.name(), b.orders(), b.cancelled(), rupees(b.sales()), rupees(b.averageOrder()), rupees(b.previousSales())));
    }

    static String staff(List<StaffLine> staff) {
        return table("Name,Orders entered,Payments taken,Amount taken (₹),Hours clocked in", staff,
                s -> row(s.name(), s.ordersTaken(), s.paymentsTaken(), rupees(s.amountTaken()), BigDecimal.valueOf(s.minutesWorked()).divide(BigDecimal.valueOf(60), 1, java.math.RoundingMode.HALF_UP)));
    }

    static String peaks(List<PeakCell> cells) {
        return table("Weekday,Hour,Average orders,Average sales (₹)", cells,
                c -> row(DayOfWeek.of(c.weekday()).getDisplayName(TextStyle.FULL, Locale.ENGLISH), "%02d:00".formatted(c.hour()), c.orders(), rupees(c.sales())));
    }

    private static <T> String table(String header, List<T> rows, Function<T, String> line) {
        StringBuilder out = new StringBuilder(header).append("\r\n");
        rows.forEach(r -> out.append(line.apply(r)).append("\r\n"));
        return out.toString();
    }

    private static String when(Instant at) {
        return at == null ? "" : WHEN.format(at);
    }

    private static BigDecimal rupees(long paise) {
        return BigDecimal.valueOf(paise, 2);
    }

    private static String row(Object... cells) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(cell(cells[i]));
        }
        return out.toString();
    }

    /** Quotes when needed, and stops a name such as "=HYPERLINK(...)" from running as a formula when the file is opened. */
    static String cell(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Number) {
            return value instanceof BigDecimal b ? b.toPlainString() : value.toString();
        }
        String text = value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            text = "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
