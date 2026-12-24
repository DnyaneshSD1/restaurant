package com.platform.billing;

import com.platform.billing.BillData.Line;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.core.io.ClassPathResource;

/** A receipt as a PDF the width of an 80 mm till roll, so it prints the same on a thermal printer or on A4. */
final class Receipts {
    private static final float WIDTH = 226.77f; // 80 mm
    private static final float MARGIN = 12;
    private static final float LINE = 12.5f;
    private static final String RUPEE = "\u20B9";

    private Receipts() {}

    private record Row(String left, String right, boolean bold, boolean centre, float size) {}

    static byte[] pdf(Bills.Receipt r) {
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(r.seller().restaurant(), null, true, true, 12));
        rows.add(new Row(r.seller().legalName(), null, false, true, 8));
        rows.add(new Row(r.seller().address(), null, false, true, 8));
        if (r.seller().gstin() != null) {
            rows.add(new Row("GSTIN " + r.seller().gstin(), null, false, true, 8));
        }
        if (r.seller().fssai() != null) {
            rows.add(new Row("FSSAI " + r.seller().fssai(), null, false, true, 8));
        }
        rows.add(new Row(title(r), null, true, true, 10));
        rows.add(new Row(r.number() == null ? "Not yet paid" : "No. " + r.number(), r.date(), false, false, 8.5f));
        rows.add(new Row(r.label(), null, false, false, 8.5f));
        rows.add(new Row("-", null, false, false, 0));
        for (Line l : r.lines()) {
            rows.add(new Row(l.name(), money(l.amount()), false, false, 8.5f));
            rows.add(new Row("  " + quantity(l.quantity()) + (l.taxRate() > 0 ? "   GST " + BigDecimal.valueOf(l.taxRate(), 2).stripTrailingZeros().toPlainString() + "%" : ""), null, false, false, 7.5f));
        }
        rows.add(new Row("-", null, false, false, 0));
        rows.add(new Row("Items", money(r.subtotal()), false, false, 8.5f));
        if (r.discount() > 0) {
            rows.add(new Row("Discount", "-" + money(r.discount()), false, false, 8.5f));
        }
        if (r.cgst() > 0) {
            rows.add(new Row("CGST", money(r.cgst()), false, false, 8.5f));
            rows.add(new Row("SGST", money(r.sgst()), false, false, 8.5f));
        }
        if (r.charges() > 0) {
            rows.add(new Row("Delivery charge", money(r.charges()), false, false, 8.5f));
        }
        if (r.roundOff() != 0) {
            rows.add(new Row("Round off", (r.roundOff() < 0 ? "-" : "") + money(Math.abs(r.roundOff())), false, false, 8.5f));
        }
        rows.add(new Row("Total", money(r.total()), true, false, 11));
        if ("CANCELLED".equals(r.status())) {
            rows.add(new Row("CANCELLED", null, true, true, 10));
        }
        rows.add(new Row("-", null, false, false, 0));
        rows.add(new Row("SAC 996331, restaurant service", null, false, true, 7));
        rows.add(new Row("Thank you", null, false, true, 8.5f));
        float height = MARGIN * 2 + rows.size() * LINE + 40;
        try (PDDocument doc = new PDDocument(); InputStream regular = new ClassPathResource("fonts/NotoSans-Regular.ttf").getInputStream();
             InputStream boldFile = new ClassPathResource("fonts/NotoSans-Bold.ttf").getInputStream()) {
            PDFont plain = PDType0Font.load(doc, regular);
            PDFont bold = PDType0Font.load(doc, boldFile);
            PDPage page = new PDPage(new PDRectangle(WIDTH, height));
            doc.addPage(page);
            try (PDPageContentStream c = new PDPageContentStream(doc, page)) {
                float y = height - MARGIN - 10;
                for (Row row : rows) {
                    if ("-".equals(row.left())) {
                        c.moveTo(MARGIN, y + 4);
                        c.lineTo(WIDTH - MARGIN, y + 4);
                        c.stroke();
                        y -= LINE * 0.7f;
                        continue;
                    }
                    PDFont font = row.bold() ? bold : plain;
                    for (String part : wrap(font, row.size(), safe(font, row.left()), row.right() == null ? WIDTH - 2 * MARGIN : WIDTH - 2 * MARGIN - 70)) {
                        float w = font.getStringWidth(part) / 1000 * row.size();
                        text(c, font, row.size(), row.centre() ? (WIDTH - w) / 2 : MARGIN, y, part);
                        if (row.right() != null) {
                            float rw = font.getStringWidth(row.right()) / 1000 * row.size();
                            text(c, font, row.size(), WIDTH - MARGIN - rw, y, row.right());
                            row = new Row(row.left(), null, row.bold(), row.centre(), row.size());
                        }
                        y -= LINE * Math.max(0.8f, row.size() / 9f);
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String title(Bills.Receipt r) {
        if (r.kind() == null) {
            return "BILL";
        }
        return switch (r.kind()) {
            case "TAX_INVOICE" -> "TAX INVOICE";
            case "BILL_OF_SUPPLY" -> "BILL OF SUPPLY";
            default -> "RECEIPT";
        };
    }

    static String money(long paise) {
        String whole = String.valueOf(paise / 100);
        String last = whole.length() > 3 ? whole.substring(whole.length() - 3) : whole;
        String head = whole.length() > 3 ? whole.substring(0, whole.length() - 3).replaceAll("(\\d)(?=(\\d\\d)+$)", "$1,") + "," : "";
        return RUPEE + head + last + "." + String.format("%02d", paise % 100);
    }

    private static String quantity(BigDecimal q) {
        return q.stripTrailingZeros().toPlainString() + " ×";
    }

    /** Leaves out characters the font cannot draw, rather than failing the whole receipt. */
    private static String safe(PDFont font, String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(cp -> {
            String ch = new String(Character.toChars(cp));
            try {
                font.encode(ch);
                out.append(ch);
            } catch (IOException | IllegalArgumentException e) {
                out.append('?');
            }
        });
        return out.toString();
    }

    private static List<String> wrap(PDFont font, float size, String text, float width) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String trial = line.isEmpty() ? word : line + " " + word;
            if (font.getStringWidth(trial) / 1000 * size > width && !line.isEmpty()) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(trial);
            }
        }
        lines.add(line.toString());
        return lines;
    }

    private static void text(PDPageContentStream c, PDFont font, float size, float x, float y, String s) throws IOException {
        c.beginText();
        c.setFont(font, size);
        c.newLineAtOffset(x, y);
        c.showText(s);
        c.endText();
    }
}
