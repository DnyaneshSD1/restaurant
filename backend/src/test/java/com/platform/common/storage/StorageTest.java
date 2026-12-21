package com.platform.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.platform.common.web.ApiException;
import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class StorageTest {
    private static byte[] jpeg(int w, int h) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                image.setRGB(x, y, (x < w / 2 ? Color.RED : Color.BLUE).getRGB());
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", out);
        return out.toByteArray();
    }

    /** The note a phone adds: this picture was taken with the camera turned (orientation 6), by a named camera. */
    private static byte[] withPhoneNotes(byte[] jpeg) throws IOException {
        byte[] maker = "SECRETCAM\0".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        DataOutputStream t = new DataOutputStream(tiff);
        t.writeBytes("MM");
        t.writeShort(42);
        t.writeInt(8);
        t.writeShort(2);
        t.writeShort(0x010F); // maker
        t.writeShort(2);
        t.writeInt(maker.length);
        t.writeInt(38);
        t.writeShort(0x0112); // orientation
        t.writeShort(3);
        t.writeInt(1);
        t.writeShort(6);
        t.writeShort(0);
        t.writeInt(0);
        t.write(maker);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        d.write(jpeg, 0, 2);
        d.writeShort(0xFFE1);
        d.writeShort(2 + 6 + tiff.size());
        d.writeBytes("Exif\0\0");
        d.write(tiff.toByteArray());
        d.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    @Test
    void aPhoneMadePictureStandsUprightAndLosesItsHiddenNotes() throws IOException {
        byte[] photo = withPhoneNotes(jpeg(400, 200));
        assertThat(new String(photo, StandardCharsets.ISO_8859_1)).contains("SECRETCAM");
        Pictures.Clean clean = Pictures.clean(photo);
        assertThat(clean.width()).isEqualTo(200);
        assertThat(clean.height()).isEqualTo(400);
        BufferedImage seen = ImageIO.read(new ByteArrayInputStream(clean.bytes()));
        assertThat(new Color(seen.getRGB(100, 50)).getRed()).isGreaterThan(200); // the left half is now the top
        assertThat(new Color(seen.getRGB(100, 350)).getBlue()).isGreaterThan(200);
        assertThat(new String(clean.bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("SECRETCAM");
    }

    @Test
    void aTinyFileThatClaimsToBeEnormousIsRefusedBeforeItIsUnpacked() throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        DataOutputStream h = new DataOutputStream(header);
        h.writeBytes("IHDR");
        h.writeInt(60_000);
        h.writeInt(60_000);
        h.write(new byte[] {8, 2, 0, 0, 0});
        CRC32 crc = new CRC32();
        crc.update(header.toByteArray());
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(png);
        d.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        d.writeInt(13);
        d.write(header.toByteArray());
        d.writeInt((int) crc.getValue());
        d.writeInt(0);
        d.writeBytes("IDAT");
        d.writeInt(0x35AF061E);
        assertThatThrownBy(() -> Pictures.clean(png.toByteArray())).isInstanceOf(ApiException.class).hasMessageContaining("too large");
    }

    @Test
    void theRealClientSpeaksToAnS3StyleServer() throws IOException {
        Map<String, byte[]> files = new ConcurrentHashMap<>();
        Map<String, String> headers = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            byte[] reply = new byte[0];
            int status = 200;
            if ("PUT".equals(x.getRequestMethod())) {
                files.put(path, x.getRequestBody().readAllBytes());
                x.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.getFirst()));
                x.getResponseHeaders().add("ETag", "\"1\"");
            } else if (files.containsKey(path)) {
                reply = files.get(path);
            } else {
                status = 404;
            }
            x.sendResponseHeaders(status, reply.length == 0 ? -1 : reply.length);
            if (reply.length > 0) {
                x.getResponseBody().write(reply);
            }
            x.close();
        });
        server.start();
        try {
            S3ObjectStore store = new S3ObjectStore("platform-media", "ap-south-1", "http://localhost:" + server.getAddress().getPort());
            store.put("t1/a.jpg", "picture".getBytes(), "image/jpeg");
            assertThat(files.get("/platform-media/t1/a.jpg")).isEqualTo("picture".getBytes());
            assertThat(headers).containsEntry("content-type", "image/jpeg").doesNotContainKey("authorization");
            assertThat(headers.get("cache-control")).contains("immutable");
            assertThat(store.get("t1/a.jpg")).isEqualTo("picture".getBytes());
            assertThatThrownBy(() -> store.get("t1/missing.jpg")).isInstanceOf(ApiException.class).hasMessageContaining("cannot be used right now");
        } finally {
            server.stop(0);
        }
    }
}
