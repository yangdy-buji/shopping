package com.yuanyuan.b2b.domain;

import java.util.Optional;

/** 按内容识别图片真实类型（扩展名与声明的类型不可信）；只收站点契约允许的 webp / jpg / png。 */
public final class SiteImages {

    private SiteImages() {}

    public record Type(String ext, String contentType) {}

    private static final Type PNG = new Type("png", "image/png");
    private static final Type JPG = new Type("jpg", "image/jpeg");
    private static final Type WEBP = new Type("webp", "image/webp");

    public static Optional<Type> sniff(byte[] b) {
        if (b == null || b.length < 12) {
            return Optional.empty();
        }
        if (at(b, 0, 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n')) {
            return Optional.of(PNG);
        }
        if (at(b, 0, 0xFF, 0xD8, 0xFF)) {
            return Optional.of(JPG);
        }
        if (at(b, 0, 'R', 'I', 'F', 'F') && at(b, 8, 'W', 'E', 'B', 'P')) {
            return Optional.of(WEBP);
        }
        return Optional.empty();
    }

    private static boolean at(byte[] b, int offset, int... expected) {
        for (int i = 0; i < expected.length; i++) {
            if ((b[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
