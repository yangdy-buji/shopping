package com.yuanyuan.growth.domain;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 模板出图请求的签名（买家站 {@code /api/internal/post-template/{template}}，平台 SPI 计划 G2 待定 G2-1）：
 * HMAC-SHA256(密钥, 规范串) 的小写十六进制。规范串 = 模板、比例、标题、副标题、过期时间（epoch 秒）、各图片地址，按此顺序用换行连接
 * （值本身不得含换行，调用方先替换为空格）。买家站 {@code frontend/buyer-web/src/lib/post-template.ts} 用同一算法，两边测试用同一组测试向量。
 */
public final class RenderSignature {

    public static final Set<String> TEMPLATES = Set.of("main-title", "price-badge", "collage");

    /** 比例 → 像素（宽 × 高）。 */
    public static final List<String> RATIOS = List.of("1:1", "4:5", "2:3", "9:16");

    private RenderSignature() {}

    public static int[] size(String ratio) {
        return switch (ratio) {
            case "1:1" -> new int[] {1080, 1080};
            case "4:5" -> new int[] {1080, 1350};
            case "2:3" -> new int[] {1000, 1500};
            case "9:16" -> new int[] {1080, 1920};
            default -> throw new IllegalArgumentException("ratio");
        };
    }

    public static String canonical(
            String template, String ratio, String title, String sub, long exp, List<String> images) {
        StringBuilder b = new StringBuilder();
        b.append(template)
                .append('\n')
                .append(ratio)
                .append('\n')
                .append(clean(title))
                .append('\n')
                .append(clean(sub))
                .append('\n')
                .append(exp);
        for (String img : images) {
            b.append('\n').append(clean(img));
        }
        return b.toString();
    }

    public static String sign(String key, String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n]+", " ");
    }
}
