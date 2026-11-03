package com.yuanyuan.product.infrastructure.review;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/**
 * 评价图片转存前的处理（迭代 5 切片 5B，变更 iteration-5 #36）：按文件头确认 JPEG / PNG / WebP，解码后重新编码为 JPEG（最长边 ≤ 2048）。
 * 重新编码会丢弃全部元数据（EXIF 中的 GPS 位置、设备序列号等），公开后不泄露个人信息。解码失败返回空（按不通过处理）。
 */
public final class ReviewImageProcessor {

    static final int MAX_EDGE = 2048;
    static final long MAX_PIXELS = 40_000_000L;

    static {
        ImageIO.scanForPlugins();
    }

    private ReviewImageProcessor() {}

    public static Optional<byte[]> sanitize(byte[] input) {
        if (input == null || input.length < 12 || !knownHeader(input)) {
            return Optional.empty();
        }
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(input));
            if (src == null || (long) src.getWidth() * src.getHeight() > MAX_PIXELS) {
                return Optional.empty();
            }
            double scale = Math.min(1.0, (double) MAX_EDGE / Math.max(src.getWidth(), src.getHeight()));
            int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
            BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, w, h);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(src, 0, 0, w, h, null);
            } finally {
                g.dispose();
            }
            return Optional.of(jpeg(rgb));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    static boolean knownHeader(byte[] b) {
        boolean jpeg = (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
        boolean png = (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
        boolean webp = b[0] == 'R'
                && b[1] == 'I'
                && b[2] == 'F'
                && b[3] == 'F'
                && b[8] == 'W'
                && b[9] == 'E'
                && b[10] == 'B'
                && b[11] == 'P';
        return jpeg || png || webp;
    }

    private static byte[] jpeg(BufferedImage img) throws IOException {
        Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName("jpeg");
        if (!it.hasNext()) {
            throw new IOException("no jpeg writer");
        }
        ImageWriter writer = it.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.85f);
            writer.write(null, new IIOImage(img, null, null), p);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
