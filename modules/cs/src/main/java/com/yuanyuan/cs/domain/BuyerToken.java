package com.yuanyuan.cs.domain;

import com.yuanyuan.common.crypto.Hashes;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * 买家端“联系客服”的签名令牌（设计 §3.1）：负载只有 buyerId、orderNo、过期时间（不含个人信息），HMAC-SHA256（应用 HMAC 密钥 + 用途前缀）签名。
 * 格式：base64url("v1|buyerId|orderNo|expEpochSeconds") + "." + hex(HMAC)。
 */
public final class BuyerToken {

    private static final String PURPOSE = "cs-buyer-token|";

    public record Claims(long buyerId, String orderNo, Instant expiresAt) {}

    private BuyerToken() {}

    public static String sign(byte[] key, long buyerId, String orderNo, Instant expiresAt) {
        String payload = "v1|" + buyerId + "|" + (orderNo == null ? "" : orderNo) + "|" + expiresAt.getEpochSecond();
        String encoded =
                Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + Hashes.hmacSha256Hex(key, PURPOSE + encoded);
    }

    /** 签名不符、格式错误或已过期返回空。 */
    public static Optional<Claims> verify(byte[] key, String token, Instant now) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        int dot = token.lastIndexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        String encoded = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        if (!Hashes.constantTimeEquals(Hashes.hmacSha256Hex(key, PURPOSE + encoded), sig)) {
            return Optional.empty();
        }
        try {
            String[] parts =
                    new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 4 || !"v1".equals(parts[0])) {
                return Optional.empty();
            }
            Instant exp = Instant.ofEpochSecond(Long.parseLong(parts[3]));
            if (!exp.isAfter(now)) {
                return Optional.empty();
            }
            return Optional.of(new Claims(Long.parseLong(parts[1]), parts[2].isEmpty() ? null : parts[2], exp));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
