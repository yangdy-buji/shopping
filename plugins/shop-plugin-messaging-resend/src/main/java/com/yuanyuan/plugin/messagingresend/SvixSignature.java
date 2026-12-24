package com.yuanyuan.plugin.messagingresend;

import com.yuanyuan.pluginkit.PluginDigests;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Resend webhook 的签名（Resend 用 Svix 投递）：签名串 {@code <svix-id>.<svix-timestamp>.<原始正文>}，HMAC-SHA256，密钥是 {@code whsec_}
 * 后面那段的 Base64 解码；{@code svix-signature} 头是空格分隔的若干 {@code v1,<Base64 签名>}（轮换密钥期间会有多个），任一相符即通过。时间戳与当前时间相差超过 5 分钟拒绝（防重放）。
 */
final class SvixSignature {

    static final Duration TOLERANCE = Duration.ofMinutes(5);
    private static final String PREFIX = "whsec_";

    private SvixSignature() {}

    /** 验签；不通过时返回原因（不含正文），通过返回 null。 */
    static String verify(String secret, String id, String timestamp, String signatures, byte[] body, Instant now) {
        if (secret == null || secret.isBlank()) {
            return "signing secret missing";
        }
        if (id == null || id.isBlank() || timestamp == null || signatures == null || signatures.isBlank()) {
            return "svix headers missing";
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            return "svix-timestamp not a number";
        }
        if (Duration.between(Instant.ofEpochSecond(ts), now).abs().compareTo(TOLERANCE) > 0) {
            return "svix-timestamp outside tolerance";
        }
        byte[] key;
        try {
            String raw = secret.trim();
            key = Base64.getDecoder().decode(raw.startsWith(PREFIX) ? raw.substring(PREFIX.length()) : raw);
        } catch (IllegalArgumentException e) {
            return "signing secret not base64";
        }
        String expected = sign(key, id, timestamp.trim(), body);
        for (String part : signatures.trim().split(" +")) {
            int comma = part.indexOf(',');
            if (comma > 0
                    && "v1".equals(part.substring(0, comma))
                    && PluginDigests.constantTimeEquals(expected, part.substring(comma + 1))) {
                return null;
            }
        }
        return "svix-signature mismatch";
    }

    static String sign(byte[] key, String id, String timestamp, byte[] body) {
        byte[] prefix = (id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8);
        byte[] content = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, content, 0, prefix.length);
        System.arraycopy(body, 0, content, prefix.length, body.length);
        return Base64.getEncoder().encodeToString(PluginDigests.hmac("HmacSHA256", key, content));
    }
}
