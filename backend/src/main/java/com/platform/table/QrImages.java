package com.platform.table;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/** Draws QR codes: a picture to use anywhere, or an A6 card to print for the table. */
final class QrImages {
    private static final int SIZE = 1024;

    private QrImages() {}

    /** Phone cameras need dark dots on a light ground. This asks for the contrast of readable text. */
    static boolean darkEnough(String hex) {
        Color c = Color.decode(hex);
        double light = 0.2126 * linear(c.getRed()) + 0.7152 * linear(c.getGreen()) + 0.0722 * linear(c.getBlue());
        return 1.05 / (light + 0.05) >= 4.5;
    }

    private static double linear(int channel) {
        double v = channel / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    static byte[] png(String url, String foreground, byte[] logo) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(draw(url, foreground, logo), "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static BufferedImage draw(String url, String foreground, byte[] logo) throws IOException {
        // The logo hides some dots, so the code then carries enough spare data to lose 30%.
        Map<EncodeHintType, Object> hints = Map.of(EncodeHintType.ERROR_CORRECTION, logo == null ? ErrorCorrectionLevel.M : ErrorCorrectionLevel.H, EncodeHintType.MARGIN, 4);
        BitMatrix dots;
        try {
            dots = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, SIZE, SIZE, hints);
        } catch (WriterException e) {
            throw new IllegalStateException(e);
        }
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        int dark = Color.decode(foreground).getRGB();
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                image.setRGB(x, y, dots.get(x, y) ? dark : 0xFFFFFF);
            }
        }
        if (logo != null) {
            BufferedImage mark = ImageIO.read(new ByteArrayInputStream(logo));
            int box = SIZE / 5;
            double scale = (box - 24.0) / Math.max(mark.getWidth(), mark.getHeight());
            int w = (int) (mark.getWidth() * scale);
            int h = (int) (mark.getHeight() * scale);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setColor(Color.WHITE);
            g.fillRect((SIZE - box) / 2, (SIZE - box) / 2, box, box);
            g.drawImage(mark, (SIZE - w) / 2, (SIZE - h) / 2, w, h, null);
            g.dispose();
        }
        return image;
    }

    static byte[] pdf(String url, String foreground, byte[] logo, String restaurant, String place) {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A6);
            document.addPage(page);
            PDImageXObject code = LosslessFactory.createFromImage(document, draw(url, foreground, logo));
            PDType1Font bold = new PDType1Font(FontName.HELVETICA_BOLD);
            PDType1Font plain = new PDType1Font(FontName.HELVETICA);
            float width = page.getMediaBox().getWidth();
            float side = 220;
            try (PDPageContentStream c = new PDPageContentStream(document, page)) {
                centre(c, bold, 18, restaurant, width, 372);
                c.drawImage(code, (width - side) / 2, 130, side, side);
                centre(c, bold, 22, place, width, 92);
                centre(c, plain, 11, "Scan to see the menu and order", width, 64);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The built-in PDF fonts hold only Latin letters. A line in another script is left off rather than printed as boxes. */
    private static void centre(PDPageContentStream c, PDType1Font font, float size, String text, float pageWidth, float y) throws IOException {
        if (text == null) {
            return;
        }
        float length;
        try {
            length = font.getStringWidth(text) / 1000;
        } catch (IllegalArgumentException e) {
            return;
        }
        float fitted = Math.min(size, (pageWidth - 40) / Math.max(length, 1));
        c.beginText();
        c.setFont(font, fitted);
        c.newLineAtOffset((pageWidth - length * fitted) / 2, y);
        c.showText(text);
        c.endText();
    }
}
