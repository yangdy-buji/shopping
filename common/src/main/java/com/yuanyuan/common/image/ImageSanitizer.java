package com.yuanyuan.common.image;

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
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/**
 * 买家上传图片公开前的处理（评价图片，变更 iteration-5 #36；头像，cn-#160）：按文件头确认 JPEG / PNG / WebP，解码后重新编码为 JPEG
 * （最长边不超过给定值，缺省 2048）。
 * 重新编码会丢弃全部元数据（EXIF 中的 GPS 位置、设备序列号等），公开后不泄露个人信息。解码失败返回空（按不通过处理）。
 */
public final class ImageSanitizer {

    static final int MAX_EDGE = 2048;
    static final long MAX_PIXELS = 40_000_000L;

    static {
        ImageIO.scanForPlugins();
    }

    private ImageSanitizer() {}

    public static Optional<byte[]> sanitize(byte[] input) {
        return sanitize(input, MAX_EDGE);
    }

    /** @param maxEdge 输出最长边（像素），不超过 {@link #MAX_EDGE}；原图更小时不放大 */
    public static Optional<byte[]> sanitize(byte[] input, int maxEdge) {
        if (input == null || input.length < 12 || !knownHeader(input)) {
            return Optional.empty();
        }
        try {
            BufferedImage src = decode(input);
            if (src == null) {
                return Optional.empty();
            }
            double scale =
                    Math.min(1.0, (double) Math.min(maxEdge, MAX_EDGE) / Math.max(src.getWidth(), src.getHeight()));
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

    /**
     * 先只读文件头里的尺寸（不解码像素），超过 {@link #MAX_PIXELS} 直接拒绝，防止高压缩比的“解压炸弹”在解码时分配 GB 级内存；
     * 大图按最长边缩样解码（setSourceSubsampling），解码内存与 MAX_EDGE 成正比。
     */
    static BufferedImage decode(byte[] input) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            if (in == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long w = reader.getWidth(0);
                long h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w * h > MAX_PIXELS) {
                    return null;
                }
                ImageReadParam param = reader.getDefaultReadParam();
                int step = (int) Math.max(1, Math.ceil((double) Math.max(w, h) / MAX_EDGE));
                if (step > 1) {
                    param.setSourceSubsampling(step, step, 0, 0);
                }
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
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
