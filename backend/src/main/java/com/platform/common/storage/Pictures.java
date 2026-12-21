package com.platform.common.storage;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.platform.common.web.ApiException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Only the pixels of an upload are kept. Drawing them again removes hidden data, such as where a photo was
 * taken, and anything that merely pretends to be a picture.
 */
@Component
public class Pictures {
    public static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final long MAX_PIXELS = 40_000_000;
    private static final int MAX_SIDE = 1600;

    public record Stored(UUID id, String url) {}

    record Clean(byte[] bytes, String type, String extension, int width, int height) {}

    private final ObjectStore store;
    private final String origin;

    Pictures(ObjectStore store, @Value("${platform.storage.media-origin}") String origin) {
        this.store = store;
        this.origin = origin;
    }

    /** Call outside a transaction: drawing and sending take too long to hold a database connection. */
    public Prepared prepare(UUID tenantId, byte[] upload) {
        Clean clean = clean(upload);
        String key = tenantId + "/" + UUID.randomUUID() + "." + clean.extension();
        store.put(key, clean.bytes(), clean.type());
        return new Prepared(key, clean.width(), clean.height(), clean.bytes().length);
    }

    public record Prepared(String key, int width, int height, int bytes) {}

    public Stored save(JdbcClient jdbc, UUID tenantId, UUID userId, Prepared p) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO upload (id, tenant_id, object_key, width, height, bytes, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .param(id).param(tenantId).param(p.key()).param(p.width()).param(p.height()).param(p.bytes()).param(userId).update();
        return new Stored(id, url(p.key()));
    }

    /** Finds only this restaurant's uploads, because row-level security hides the rest. */
    public String key(JdbcClient jdbc, String field, UUID uploadId) {
        return jdbc.sql("SELECT object_key FROM upload WHERE id = ?").param(uploadId).query(String.class).optional()
                .orElseThrow(() -> ApiException.field(field, "Upload the picture again."));
    }

    public String url(String key) {
        return key == null ? null : origin + "/" + key;
    }

    public byte[] load(String key) {
        return store.get(key);
    }

    static Clean clean(byte[] upload) {
        if (upload.length > MAX_BYTES) {
            throw bad("Use a picture smaller than 5 MB.");
        }
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw bad("Use a JPEG or PNG picture.");
            }
            ImageReader reader = readers.next();
            try {
                if (!Set.of("jpeg", "png").contains(reader.getFormatName().toLowerCase())) {
                    throw bad("Use a JPEG or PNG picture.");
                }
                reader.setInput(in);
                // Read the size first: a tiny file can claim to unpack into gigabytes.
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                    throw bad("This picture is too large. Use one under 40 megapixels.");
                }
                return draw(reader.read(0), orientation(upload));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw bad("This picture could not be read. Try saving it again as a JPEG.");
        }
    }

    private static Clean draw(BufferedImage source, int orientation) throws IOException {
        double scale = Math.min(1, (double) MAX_SIDE / Math.max(source.getWidth(), source.getHeight()));
        int w = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(source.getHeight() * scale));
        boolean sideways = orientation >= 5;
        boolean clear = source.getColorModel().hasAlpha();
        BufferedImage out = new BufferedImage(sideways ? h : w, sideways ? w : h, clear ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        if (!clear) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, out.getWidth(), out.getHeight());
        }
        g.transform(upright(orientation, w, h));
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (clear) {
            ImageIO.write(out, "png", bytes);
            return new Clean(bytes.toByteArray(), "image/png", "png", out.getWidth(), out.getHeight());
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam quality = writer.getDefaultWriteParam();
        quality.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        quality.setCompressionQuality(0.85f);
        try (var target = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(target);
            writer.write(null, new IIOImage(out, null, null), quality);
        } finally {
            writer.dispose();
        }
        return new Clean(bytes.toByteArray(), "image/jpeg", "jpg", out.getWidth(), out.getHeight());
    }

    /** Phones save photos as the sensor saw them and note which way is up. */
    private static int orientation(byte[] upload) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(upload));
            ExifIFD0Directory exif = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            Integer value = exif == null ? null : exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
            return value == null || value < 1 || value > 8 ? 1 : value;
        } catch (Exception e) {
            return 1; // a picture without readable notes is shown as it is
        }
    }

    private static AffineTransform upright(int orientation, int w, int h) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> new AffineTransform();
        };
    }

    private static ApiException bad(String message) {
        return ApiException.field("picture", message);
    }
}
