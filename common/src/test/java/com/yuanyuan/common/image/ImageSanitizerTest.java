package com.yuanyuan.common.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ImageSanitizerTest {

    @Test
    void decompressionBombIsRejectedBeforeDecoding() throws Exception {
        // 头部声明 60000 × 60000（36 亿像素），IDAT 只有一行压缩数据：只读尺寸就拒绝，不分配像素内存
        byte[] bomb = png(60_000, 60_000, new byte[1 + 60_000 * 3]);
        assertThat(bomb.length).isLessThan(1024 * 1024);
        assertThat(ImageSanitizer.sanitize(bomb)).isEmpty();
    }

    @Test
    void largeImagesAreSubsampledAndReencodedWithoutMetadata() throws Exception {
        BufferedImage big = new BufferedImage(5000, 1000, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(big, "png", out);
        byte[] clean = ImageSanitizer.sanitize(out.toByteArray()).orElseThrow();
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(clean));
        assertThat(Math.max(back.getWidth(), back.getHeight())).isLessThanOrEqualTo(ImageSanitizer.MAX_EDGE);
        assertThat(clean[0] & 0xFF).isEqualTo(0xFF);
        assertThat(new String(clean, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
    }

    @Test
    void outputEdgeCanBeSmallerAndSmallImagesAreNotEnlarged() throws Exception {
        assertThat(edge(ImageSanitizer.sanitize(solid(1000, 500), 640).orElseThrow()))
                .isEqualTo(640);
        assertThat(edge(ImageSanitizer.sanitize(solid(132, 132), 640).orElseThrow()))
                .isEqualTo(132);
    }

    private static byte[] solid(int w, int h) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    private static int edge(byte[] image) throws Exception {
        BufferedImage b = ImageIO.read(new ByteArrayInputStream(image));
        return Math.max(b.getWidth(), b.getHeight());
    }

    @Test
    void nonImagesAreRejected() {
        assertThat(ImageSanitizer.sanitize("GIF89a-not-allowed".getBytes(StandardCharsets.US_ASCII)))
                .isEmpty();
        assertThat(ImageSanitizer.sanitize(null)).isEmpty();
    }

    /** 手工拼 PNG：IHDR 声明 w × h（RGB 8 位），IDAT 为给定原始行数据的压缩结果。 */
    static byte[] png(int w, int h, byte[] rawRows) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
        ihdr.write(int32(w));
        ihdr.write(int32(h));
        ihdr.write(new byte[] {8, 2, 0, 0, 0});
        chunk(out, "IHDR", ihdr.toByteArray());
        Deflater d = new Deflater();
        d.setInput(rawRows);
        d.finish();
        byte[] buf = new byte[rawRows.length + 64];
        int n = d.deflate(buf);
        byte[] idat = java.util.Arrays.copyOf(buf, n);
        chunk(out, "IDAT", idat);
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws Exception {
        out.write(int32(data.length));
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        out.write(t);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        out.write(int32((int) crc.getValue()));
    }

    static byte[] int32(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }
}
