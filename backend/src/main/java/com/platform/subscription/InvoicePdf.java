package com.platform.subscription;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

/** A subscription invoice on A4: seller, buyer, the line, tax split by place of supply, and the total. */
final class InvoicePdf {
    private static final float LEFT = 56;
    private static final float RIGHT = PDRectangle.A4.getWidth() - 56;

    private InvoicePdf() {}

    static byte[] pdf(PlatformBilling.Paper p) {
        JsonNode s = p.snapshot();
        try (PDDocument doc = new PDDocument(); InputStream regular = new ClassPathResource("fonts/NotoSans-Regular.ttf").getInputStream();
             InputStream boldFile = new ClassPathResource("fonts/NotoSans-Bold.ttf").getInputStream()) {
            PDFont plain = PDType0Font.load(doc, regular);
            PDFont bold = PDType0Font.load(doc, boldFile);
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream c = new PDPageContentStream(doc, page)) {
                float y = PDRectangle.A4.getHeight() - 64;
                text(c, bold, 18, LEFT, y, s.path("title").asString("Invoice"));
                right(c, plain, 10, y, "No. " + p.number());
                y -= 16;
                right(c, plain, 10, y, "Date " + PlatformBilling.date(p.issuedAt()));
                y -= 30;
                JsonNode seller = s.path("seller");
                text(c, bold, 11, LEFT, y, seller.path("name").asString());
                text(c, bold, 11, 320, y, "Billed to");
                y -= 15;
                text(c, plain, 9, LEFT, y, seller.path("address").asString());
                text(c, plain, 10, 320, y, s.path("buyer").path("name").asString());
                y -= 13;
                if (!seller.path("gstin").asString().isEmpty()) {
                    text(c, plain, 9, LEFT, y, "GSTIN " + seller.path("gstin").asString());
                }
                if (!s.path("buyer").path("gstin").asString().isEmpty()) {
                    text(c, plain, 9, 320, y, "GSTIN " + s.path("buyer").path("gstin").asString());
                }
                y -= 13;
                text(c, plain, 9, 320, y, "Place of supply: state " + s.path("placeOfSupply").asString());
                y -= 30;
                text(c, bold, 10, LEFT, y, "Description");
                text(c, bold, 10, 360, y, "SAC");
                right(c, bold, 10, y, "Amount");
                y -= 6;
                rule(c, y);
                y -= 16;
                for (JsonNode line : s.path("lines")) {
                    text(c, plain, 10, LEFT, y, line.path("description").asString());
                    text(c, plain, 10, 360, y, line.path("sac").asString());
                    right(c, plain, 10, y, money(line.path("amount").asLong()));
                    y -= 16;
                }
                rule(c, y + 6);
                y -= 10;
                y = row(c, plain, y, "Subtotal", money(p.subtotal()));
                if (p.credit() > 0) {
                    y = row(c, plain, y, "Credit for unused days", "-" + money(p.credit()));
                }
                if (p.discount() > 0) {
                    y = row(c, plain, y, "Offer " + s.path("offer").asString(""), "-" + money(p.discount()));
                }
                int rate = s.path("taxRate").asInt();
                if (rate > 0) {
                    String half = BigDecimal.valueOf(rate, 2).divide(BigDecimal.valueOf(2)).stripTrailingZeros().toPlainString() + "%";
                    if (p.intraState()) {
                        long cgst = p.tax() / 2;
                        y = row(c, plain, y, "CGST " + half, money(cgst));
                        y = row(c, plain, y, "SGST " + half, money(p.tax() - cgst));
                    } else {
                        y = row(c, plain, y, "IGST " + BigDecimal.valueOf(rate, 2).stripTrailingZeros().toPlainString() + "%", money(p.tax()));
                    }
                }
                y -= 4;
                text(c, bold, 12, 360, y, "Total");
                right(c, bold, 12, y, money(p.total()));
                y -= 30;
                String state = switch (p.status()) {
                    case "PAID" -> "Paid on " + PlatformBilling.date(p.paidAt()) + ". Thank you.";
                    case "VOID" -> "This invoice was voided.";
                    default -> "Not yet paid.";
                };
                text(c, plain, 10, LEFT, y, state);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static float row(PDPageContentStream c, PDFont f, float y, String label, String value) throws IOException {
        text(c, f, 10, 360, y, label);
        right(c, f, 10, y, value);
        return y - 15;
    }

    private static void rule(PDPageContentStream c, float y) throws IOException {
        c.moveTo(LEFT, y);
        c.lineTo(RIGHT, y);
        c.stroke();
    }

    private static void right(PDPageContentStream c, PDFont f, float size, float y, String s) throws IOException {
        text(c, f, size, RIGHT - f.getStringWidth(s) / 1000 * size, y, s);
    }

    private static void text(PDPageContentStream c, PDFont f, float size, float x, float y, String s) throws IOException {
        c.beginText();
        c.setFont(f, size);
        c.newLineAtOffset(x, y);
        c.showText(s == null ? "" : s);
        c.endText();
    }

    static String money(long paise) {
        return PlatformBilling.money(paise);
    }
}
